package com.projectmediapro.app.editor

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectmediapro.app.playback.StudioPlaybackEngine
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.NewsTemplateId
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.overlayClips
import com.projectmediapro.core.model.textClips
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Single-coordinator direct on-canvas manipulation layer rendered inside the preview stage
 * [BoxWithConstraints]. Uses exactly ONE [pointerInput] scope (`awaitEachPointerEventScope`)
 * to handle:
 * - Topmost-first tap selection & tap-empty-space deselection
 * - Double-tap to open existing edit sheets (text, captions, news, morph shape, brush stroke)
 * - Single-finger select + drag move with center/edge snap guides and [LocalHapticFeedback] ticks
 * - Two-finger simultaneous pinch-scale + twist-rotate + pan
 * - Aspect-locked corner resize handles, rotation handle, and delete (`×`) button (>= 48dp hit targets, inset-safe)
 * - Automatic playback pause on gesture start & single undoable commit at gesture end
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun CanvasDirectManipulationOverlay(
    loaded: EditorUiState.Loaded,
    engine: StudioPlaybackEngine,
    playheadFlow: StateFlow<Long>,
    stageWidthPx: Float,
    stageHeightPx: Float,
    liveOverride: CanvasLiveOverride?,
    activeSnap: SnapGuideResult?,
    onLiveOverrideChange: (CanvasLiveOverride?) -> Unit,
    onActiveSnapChange: (SnapGuideResult?) -> Unit,
    onEvent: (EditorEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playheadMs by playheadFlow.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val primaryColor = MaterialTheme.colorScheme.primary
    val errorColor = MaterialTheme.colorScheme.error
    val snapColor = Color(0xFF38BDF8)

    val viewport = remember(stageWidthPx, stageHeightPx) {
        CanvasViewportMetrics(
            leftPx = 0f,
            topPx = 0f,
            widthPx = stageWidthPx.coerceAtLeast(1f),
            heightPx = stageHeightPx.coerceAtLeast(1f),
        )
    }

    val hitBoxes = remember(loaded, playheadMs, liveOverride, stageWidthPx, stageHeightPx) {
        buildVisibleHitBoxes(
            loaded = loaded,
            engine = engine,
            playheadMs = playheadMs,
            stageWidthPx = stageWidthPx,
            stageHeightPx = stageHeightPx,
            liveOverride = liveOverride,
        )
    }

    val selectedTarget: CanvasTransformTarget? = remember(
        loaded.selectedClipId,
        loaded.selectedNewsOverlayId,
        loaded.isCaptionsSelected,
        loaded.project,
    ) {
        when {
            loaded.isCaptionsSelected && loaded.captionDocument != null -> CanvasTransformTarget.CaptionLayer
            loaded.selectedNewsOverlayId != null -> CanvasTransformTarget.NewsOverlay(loaded.selectedNewsOverlayId)
            loaded.selectedClipId != null -> {
                val loc = loaded.project.findClipLocation(loaded.selectedClipId)
                when (loc?.trackType) {
                    com.projectmediapro.core.model.TrackType.OVERLAY -> CanvasTransformTarget.OverlayClip(loc.clip.id)
                    com.projectmediapro.core.model.TrackType.TEXT -> CanvasTransformTarget.TextClip(loc.clip.id)
                    else -> null
                }
            }
            else -> null
        }
    }

    val selectedBox = remember(hitBoxes, selectedTarget) {
        selectedTarget?.let { target -> hitBoxes.lastOrNull { it.target == target } }
    }

    val rotateStemPx = with(density) { 28.dp.toPx() }
    val safeInsetPx = with(density) { 18.dp.toPx() }
    val handleHitRadiusPx = with(density) { 24.dp.toPx() } // 48dp hit diameter
    val handleVisualRadiusPx = with(density) { 8.dp.toPx() }
    val deleteVisualRadiusPx = with(density) { 12.dp.toPx() }
    val touchSlopPx = with(density) { 6.dp.toPx() }

    val selectedHandles = remember(selectedBox, viewport, rotateStemPx, safeInsetPx) {
        selectedBox?.let {
            CanvasDirectManipulation.computeHandlePositions(
                box = it,
                viewport = viewport,
                rotateStemPx = rotateStemPx,
                safeInsetPx = safeInsetPx,
            )
        }
    }

    val latestLoaded by rememberUpdatedState(loaded)
    val latestHitBoxes by rememberUpdatedState(hitBoxes)
    val latestSelectedBox by rememberUpdatedState(selectedBox)
    val latestSelectedHandles by rememberUpdatedState(selectedHandles)
    val latestViewport by rememberUpdatedState(viewport)
    val latestOnEvent by rememberUpdatedState(onEvent)
    val latestOnLiveOverride by rememberUpdatedState(onLiveOverrideChange)
    val latestOnActiveSnap by rememberUpdatedState(onActiveSnapChange)

    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f) }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                var lastTapTimeMs = 0L
                var lastTapTarget: CanvasTransformTarget? = null

                awaitPointerEventScope {
                    while (true) {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        if (latestLoaded.isBusy) continue

                        val downPos = firstDown.position
                        val curViewport = latestViewport
                        val curSelBox = latestSelectedBox
                        val curHandles = latestSelectedHandles

                        // 1. Check handles of currently selected target first (>= 48dp hit radius)
                        val hitHandle = if (curSelBox != null && curHandles != null) {
                            CanvasDirectManipulation.hitTestHandle(
                                screenX = downPos.x,
                                screenY = downPos.y,
                                handles = curHandles,
                                handleHitRadiusPx = handleHitRadiusPx,
                                allowResize = curSelBox.allowMoveAndScale,
                            )
                        } else {
                            CanvasHandleKind.NONE
                        }

                        // 2. Otherwise hit-test visible objects topmost-first
                        val hitBox = if (hitHandle != CanvasHandleKind.NONE) {
                            curSelBox
                        } else {
                            CanvasDirectManipulation.hitTestTopmost(
                                screenX = downPos.x,
                                screenY = downPos.y,
                                boxesBottomToTop = latestHitBoxes,
                                viewport = curViewport,
                                minTouchSlopPx = with(density) { 12.dp.toPx() },
                            )
                        }

                        if (hitBox == null && hitHandle == CanvasHandleKind.NONE) {
                            // Empty space: check if this is a clean tap to deselect
                            var moved = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val anyDown = event.changes.any { it.pressed }
                                val p = event.changes.firstOrNull()?.position
                                if (p != null && hypot(p.x - downPos.x, p.y - downPos.y) > touchSlopPx) {
                                    moved = true
                                }
                                if (!anyDown) break
                            }
                            if (!moved && (
                                    latestLoaded.selectedClipId != null ||
                                        latestLoaded.selectedNewsOverlayId != null ||
                                        latestLoaded.isCaptionsSelected
                                    )
                            ) {
                                latestOnEvent(EditorEvent.ClearSelection)
                            }
                            continue
                        }

                        val activeBox = hitBox ?: continue
                        val activeTarget = activeBox.target
                        val initialSize = resolveCurrentSizeValue(latestLoaded, activeTarget)
                        val initialCenterX = activeBox.centerX
                        val initialCenterY = activeBox.centerY
                        val initialRotation = activeBox.rotationDegrees
                        val boxCenterScreen = CanvasDirectManipulation.mapCanvasToScreen(
                            initialCenterX,
                            initialCenterY,
                            curViewport,
                        )
                        val startPointerDistFromCenter = hypot(
                            downPos.x - boxCenterScreen.x,
                            downPos.y - boxCenterScreen.y,
                        )

                        var currentOverride = CanvasLiveOverride(
                            target = activeTarget,
                            centerX = initialCenterX,
                            centerY = initialCenterY,
                            sizeValue = initialSize,
                            rotationDegrees = initialRotation,
                        )
                        var hasMutated = false
                        var pausedOnStart = false
                        var wasSnappedV = false
                        var wasSnappedH = false
                        var wasSnappedRot = false
                        var multiTouchEngaged = false

                        fun ensureGestureStarted() {
                            if (!pausedOnStart) {
                                pausedOnStart = true
                                engine.pause()
                                if (curSelBox?.target != activeTarget) {
                                    dispatchSelectTarget(activeTarget, latestOnEvent)
                                }
                            }
                        }

                        fun updateSnapHaptics(snap: SnapGuideResult) {
                            val enteredV = snap.snappedVerticalLine != null && !wasSnappedV
                            val enteredH = snap.snappedHorizontalLine != null && !wasSnappedH
                            val enteredR = snap.snappedRotation && !wasSnappedRot
                            if (enteredV || enteredH || enteredR) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            wasSnappedV = snap.snappedVerticalLine != null
                            wasSnappedH = snap.snappedHorizontalLine != null
                            wasSnappedRot = snap.snappedRotation
                            latestOnActiveSnap(if (snap.anySnapped) snap else null)
                        }

                        // Consume initial down when interacting with a handle or active object
                        firstDown.consume()

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressedChanges = event.changes.filter { it.pressed }
                            if (pressedChanges.isEmpty()) break

                            if (hitHandle == CanvasHandleKind.DELETE) {
                                // Wait for release near delete button
                                event.changes.forEach { it.consume() }
                                continue
                            }

                            if (pressedChanges.size >= 2) {
                                multiTouchEngaged = true
                                val zoom = if (activeBox.allowMoveAndScale) event.calculateZoom() else 1f
                                val rotationDelta = event.calculateRotation()
                                val pan = if (activeBox.allowMoveAndScale) event.calculatePan() else Offset.Zero
                                if (abs(zoom - 1f) > 0.002f || abs(rotationDelta) > 0.1f || hypot(pan.x, pan.y) > 0.5f) {
                                    ensureGestureStarted()
                                    val (nextOv, snap) = CanvasDirectManipulation.applyPinchRotatePan(
                                        target = activeTarget,
                                        currentCenterX = currentOverride.centerX,
                                        currentCenterY = currentOverride.centerY,
                                        currentSizeValue = currentOverride.sizeValue,
                                        currentRotationDegrees = currentOverride.rotationDegrees,
                                        zoomFactor = zoom,
                                        rotationDeltaDegrees = rotationDelta,
                                        panDeltaXPx = pan.x,
                                        panDeltaYPx = pan.y,
                                        viewport = curViewport,
                                    )
                                    currentOverride = nextOv
                                    hasMutated = true
                                    latestOnLiveOverride(currentOverride)
                                    updateSnapHaptics(snap)
                                    event.changes.forEach { it.consume() }
                                }
                            } else if (!multiTouchEngaged) {
                                val pointer = pressedChanges.first()
                                val curPos = pointer.position
                                val movedDist = hypot(curPos.x - downPos.x, curPos.y - downPos.y)
                                if (movedDist > touchSlopPx || hasMutated) {
                                    ensureGestureStarted()
                                    when (hitHandle) {
                                        CanvasHandleKind.TOP_LEFT,
                                        CanvasHandleKind.TOP_RIGHT,
                                        CanvasHandleKind.BOTTOM_LEFT,
                                        CanvasHandleKind.BOTTOM_RIGHT -> {
                                            val curDist = hypot(
                                                curPos.x - boxCenterScreen.x,
                                                curPos.y - boxCenterScreen.y,
                                            )
                                            currentOverride = CanvasDirectManipulation.applyCornerResize(
                                                target = activeTarget,
                                                centerX = initialCenterX,
                                                centerY = initialCenterY,
                                                startSizeValue = initialSize,
                                                startPointerDistPx = startPointerDistFromCenter,
                                                currentPointerDistPx = curDist,
                                                currentRotationDegrees = initialRotation,
                                            )
                                            hasMutated = true
                                            latestOnLiveOverride(currentOverride)
                                        }
                                        CanvasHandleKind.ROTATE -> {
                                            val (nextOv, snap) = CanvasDirectManipulation.applyRotateHandle(
                                                target = activeTarget,
                                                centerX = initialCenterX,
                                                centerY = initialCenterY,
                                                sizeValue = initialSize,
                                                boxCenterScreenX = boxCenterScreen.x,
                                                boxCenterScreenY = boxCenterScreen.y,
                                                startPointerX = downPos.x,
                                                startPointerY = downPos.y,
                                                currentPointerX = curPos.x,
                                                currentPointerY = curPos.y,
                                                startRotationDegrees = initialRotation,
                                            )
                                            currentOverride = nextOv
                                            hasMutated = true
                                            latestOnLiveOverride(currentOverride)
                                            updateSnapHaptics(snap)
                                        }
                                        else -> if (activeBox.allowMoveAndScale) {
                                            val (nextOv, snap) = CanvasDirectManipulation.applyDrag(
                                                target = activeTarget,
                                                startCenterX = initialCenterX,
                                                startCenterY = initialCenterY,
                                                deltaXPx = curPos.x - downPos.x,
                                                deltaYPx = curPos.y - downPos.y,
                                                viewport = curViewport,
                                                currentSizeValue = initialSize,
                                                currentRotationDegrees = initialRotation,
                                            )
                                            currentOverride = nextOv
                                            hasMutated = true
                                            latestOnLiveOverride(currentOverride)
                                            updateSnapHaptics(snap)
                                        }
                                    }
                                    pointer.consume()
                                }
                            }
                        }

                        // Gesture ended: clear snap guides & live override, commit ONE undoable mutation
                        latestOnActiveSnap(null)
                        if (hitHandle == CanvasHandleKind.DELETE) {
                            dispatchDeleteTarget(activeTarget, latestOnEvent)
                        } else if (hasMutated) {
                            commitTransformOverride(latestLoaded, currentOverride, latestOnEvent)
                            latestOnLiveOverride(null)
                        } else {
                            latestOnLiveOverride(null)
                            // Pure tap: select target, or double-tap to open existing editor sheet
                            val now = SystemClock.uptimeMillis()
                            val isDoubleTap = (now - lastTapTimeMs) <= 320L && lastTapTarget == activeTarget
                            lastTapTimeMs = now
                            lastTapTarget = activeTarget

                            dispatchSelectTarget(activeTarget, latestOnEvent)
                            if (isDoubleTap) {
                                lastTapTimeMs = 0L
                                dispatchDoubleTapEdit(latestLoaded, activeTarget, latestOnEvent)
                            }
                        }
                    }
                }
            },
    ) {
        // 1. Draw active alignment snap guides
        val snap = activeSnap
        if (snap != null) {
            snap.snappedVerticalLine?.let { xFrac ->
                val xPx = xFrac * size.width
                drawLine(
                    color = snapColor,
                    start = Offset(xPx, 0f),
                    end = Offset(xPx, size.height),
                    strokeWidth = 2.dp.toPx(),
                    pathEffect = if (abs(xFrac - 0.5f) < 0.01f) null else dashEffect,
                )
            }
            snap.snappedHorizontalLine?.let { yFrac ->
                val yPx = yFrac * size.height
                drawLine(
                    color = snapColor,
                    start = Offset(0f, yPx),
                    end = Offset(size.width, yPx),
                    strokeWidth = 2.dp.toPx(),
                    pathEffect = if (abs(yFrac - 0.5f) < 0.01f) null else dashEffect,
                )
            }
        }

        // 2. Draw selection chrome (bounding box, 4 corner handles, rotate handle, delete × badge)
        val selBox = selectedBox
        val handles = selectedHandles
        if (selBox != null && handles != null) {
            val center = CanvasDirectManipulation.mapCanvasToScreen(selBox.centerX, selBox.centerY, viewport)
            val halfW = (selBox.widthFraction * viewport.widthPx * 0.5f).coerceAtLeast(24f)
            val halfH = (selBox.heightFraction * viewport.heightPx * 0.5f).coerceAtLeast(24f)

            rotate(degrees = selBox.rotationDegrees, pivot = Offset(center.x, center.y)) {
                drawRect(
                    color = primaryColor,
                    topLeft = Offset(center.x - halfW, center.y - halfH),
                    size = Size(halfW * 2f, halfH * 2f),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }

            // Stem from box center-edge to rotate handle
            val bottomMidX = (handles.bottomLeft.x + handles.bottomRight.x) * 0.5f
            val bottomMidY = (handles.bottomLeft.y + handles.bottomRight.y) * 0.5f
            val topMidX = (handles.topLeft.x + handles.topRight.x) * 0.5f
            val topMidY = (handles.topLeft.y + handles.topRight.y) * 0.5f
            val stemAnchor = if (hypot(handles.rotate.x - bottomMidX, handles.rotate.y - bottomMidY) <=
                hypot(handles.rotate.x - topMidX, handles.rotate.y - topMidY)
            ) {
                Offset(bottomMidX, bottomMidY)
            } else {
                Offset(topMidX, topMidY)
            }
            drawLine(
                color = primaryColor,
                start = stemAnchor,
                end = Offset(handles.rotate.x, handles.rotate.y),
                strokeWidth = 1.5.dp.toPx(),
            )

            // 4 corner resize handles (hidden for rotate-only templates like CALLOUT_ANNOTATOR)
            if (selBox.allowMoveAndScale) {
                val corners = listOf(handles.topLeft, handles.topRight, handles.bottomLeft, handles.bottomRight)
                for (pt in corners) {
                    val c = Offset(pt.x, pt.y)
                    drawCircle(color = Color.White, radius = handleVisualRadiusPx, center = c)
                    drawCircle(
                        color = primaryColor,
                        radius = handleVisualRadiusPx,
                        center = c,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }

            // Rotation handle
            val rotCenter = Offset(handles.rotate.x, handles.rotate.y)
            drawCircle(color = primaryColor, radius = handleVisualRadiusPx * 1.2f, center = rotCenter)
            drawCircle(
                color = Color.White,
                radius = handleVisualRadiusPx * 0.55f,
                center = rotCenter,
                style = Stroke(width = 1.8.dp.toPx()),
            )

            // Delete (×) badge
            val delCenter = Offset(handles.delete.x, handles.delete.y)
            drawCircle(color = errorColor, radius = deleteVisualRadiusPx, center = delCenter)
            val xOff = deleteVisualRadiusPx * 0.42f
            drawLine(
                color = Color.White,
                start = Offset(delCenter.x - xOff, delCenter.y - xOff),
                end = Offset(delCenter.x + xOff, delCenter.y + xOff),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
            drawLine(
                color = Color.White,
                start = Offset(delCenter.x + xOff, delCenter.y - xOff),
                end = Offset(delCenter.x - xOff, delCenter.y + xOff),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun buildVisibleHitBoxes(
    loaded: EditorUiState.Loaded,
    engine: StudioPlaybackEngine,
    playheadMs: Long,
    stageWidthPx: Float,
    stageHeightPx: Float,
    liveOverride: CanvasLiveOverride?,
): List<CanvasHitBox> {
    val boxes = mutableListOf<CanvasHitBox>()
    val project = loaded.project
    val stageAspect = (stageWidthPx / stageHeightPx.coerceAtLeast(1f)).coerceIn(0.25f, 4f)

    // 1. Overlays (PiP video, images/stickers, morph shapes, brush strokes)
    for (overlay in project.overlayClips()) {
        val start = overlay.startTimeMs.coerceAtLeast(0L)
        val dur = TimelineSanitizer.effectiveDurationMs(overlay)
        if (dur <= 0L || playheadMs < start || playheadMs >= start + dur) continue
        val target = CanvasTransformTarget.OverlayClip(overlay.id)
        val ov = liveOverride?.takeIf { it.target == target }
        val widthFrac = (ov?.sizeValue ?: overlay.overlayWidthFraction)
            .coerceIn(Clip.MIN_OVERLAY_WIDTH_FRACTION, Clip.MAX_OVERLAY_WIDTH_FRACTION)
        val heightFrac = when {
            overlay.isMorphShape -> (widthFrac * stageAspect).coerceIn(0.10f, 1.0f)
            overlay.isBrushStroke -> widthFrac.coerceIn(0.10f, 1.0f)
            overlay.isVideo -> {
                val vs = engine.pipPlayer(overlay.id)?.videoSize
                val pipRatio = if (vs != null && vs.width > 0 && vs.height > 0) {
                    (vs.width.toFloat() / vs.height.toFloat()).coerceIn(0.25f, 4f)
                } else {
                    16f / 9f
                }
                (widthFrac * stageAspect / pipRatio).coerceIn(0.10f, 1.0f)
            }
            else -> (widthFrac * stageAspect * 0.75f).coerceIn(0.10f, 1.0f)
        }
        boxes.add(
            CanvasHitBox(
                target = target,
                centerX = ov?.centerX ?: overlay.overlayCenterX,
                centerY = ov?.centerY ?: overlay.overlayCenterY,
                widthFraction = widthFrac,
                heightFraction = heightFrac,
                rotationDegrees = ov?.rotationDegrees ?: overlay.rotationDegrees.toFloat(),
            ),
        )
    }

    // 2. Text overlays
    for (textClip in project.textClips()) {
        val start = textClip.startTimeMs.coerceAtLeast(0L)
        val dur = TimelineSanitizer.effectiveDurationMs(textClip)
        if (dur <= 0L || playheadMs < start || playheadMs >= start + dur) continue
        val target = CanvasTransformTarget.TextClip(textClip.id)
        val ov = liveOverride?.takeIf { it.target == target }
        val widthFrac = (ov?.sizeValue ?: textClip.overlayWidthFraction)
            .coerceIn(CanvasDirectManipulation.MIN_TEXT_WIDTH_FRAC, CanvasDirectManipulation.MAX_TEXT_WIDTH_FRAC)
        val lineCount = textClip.textContent.orEmpty().lines().size.coerceIn(1, 5)
        val fontSp = (textClip.textStyle?.fontSizeSp ?: 20f).coerceIn(12f, 64f)
        val heightFrac = ((fontSp / 220f) * lineCount + 0.05f).coerceIn(0.09f, 0.55f)
        boxes.add(
            CanvasHitBox(
                target = target,
                centerX = ov?.centerX ?: textClip.overlayCenterX,
                centerY = ov?.centerY ?: textClip.overlayCenterY,
                widthFraction = widthFrac,
                heightFraction = heightFrac,
                rotationDegrees = ov?.rotationDegrees ?: textClip.rotationDegrees.toFloat(),
            ),
        )
    }

    // 3. Broadcast News overlays (in draw order so last drawn is topmost)
    for (news in project.newsOverlays) {
        if (playheadMs < news.startTimeMs || playheadMs >= news.endTimeMs) continue
        val target = CanvasTransformTarget.NewsOverlay(news.id)
        val ov = liveOverride?.takeIf { it.target == target }
        val scale = (ov?.sizeValue ?: news.motion.scale)
            .coerceIn(CanvasDirectManipulation.MIN_NEWS_SCALE, CanvasDirectManipulation.MAX_NEWS_SCALE)
        boxes.add(
            CanvasHitBox(
                target = target,
                centerX = ov?.centerX ?: news.motion.anchorX,
                centerY = ov?.centerY ?: news.motion.anchorY,
                widthFraction = (0.48f * scale).coerceIn(0.14f, 0.96f),
                heightFraction = (0.14f * scale).coerceIn(0.10f, 0.48f),
                rotationDegrees = ov?.rotationDegrees ?: news.motion.rotationDegrees,
                scale = scale,
                allowMoveAndScale = news.templateId != NewsTemplateId.CALLOUT_ANNOTATOR,
            ),
        )
    }

    // 4. Captions (topmost layer when caption document has lines)
    val doc = loaded.captionDocument
    if (doc != null && doc.lines.isNotEmpty()) {
        val target = CanvasTransformTarget.CaptionLayer
        val ov = liveOverride?.takeIf { it.target == target }
        val style = doc.style
        val fontScale = (ov?.sizeValue ?: style.fontSizeScale).coerceIn(0.5f, 2.2f)
        boxes.add(
            CanvasHitBox(
                target = target,
                centerX = ov?.centerX ?: style.xFraction,
                centerY = ov?.centerY ?: style.yFraction,
                widthFraction = (0.62f * fontScale).coerceIn(0.24f, 0.95f),
                heightFraction = (0.14f * fontScale).coerceIn(0.10f, 0.42f),
                rotationDegrees = ov?.rotationDegrees ?: style.rotationDegrees,
                scale = fontScale,
            ),
        )
    }

    return boxes
}

private fun resolveCurrentSizeValue(
    loaded: EditorUiState.Loaded,
    target: CanvasTransformTarget,
): Float = when (target) {
    is CanvasTransformTarget.OverlayClip ->
        loaded.clipFor(target.clipId)?.overlayWidthFraction ?: Clip.DEFAULT_OVERLAY_WIDTH_FRACTION
    is CanvasTransformTarget.TextClip ->
        loaded.clipFor(target.clipId)?.overlayWidthFraction ?: 0.8f
    CanvasTransformTarget.CaptionLayer ->
        loaded.captionDocument?.style?.fontSizeScale ?: 1.0f
    is CanvasTransformTarget.NewsOverlay ->
        loaded.project.newsOverlays.firstOrNull { it.id == target.overlayId }?.motion?.scale ?: 1.0f
}

private fun dispatchSelectTarget(
    target: CanvasTransformTarget,
    onEvent: (EditorEvent) -> Unit,
) {
    when (target) {
        is CanvasTransformTarget.OverlayClip -> onEvent(EditorEvent.SelectClip(target.clipId))
        is CanvasTransformTarget.TextClip -> onEvent(EditorEvent.SelectClip(target.clipId))
        CanvasTransformTarget.CaptionLayer -> onEvent(EditorEvent.SelectCaptions)
        is CanvasTransformTarget.NewsOverlay -> onEvent(EditorEvent.SelectNewsOverlay(target.overlayId))
    }
}

private fun dispatchDeleteTarget(
    target: CanvasTransformTarget,
    onEvent: (EditorEvent) -> Unit,
) {
    when (target) {
        is CanvasTransformTarget.OverlayClip -> onEvent(EditorEvent.RequestRemoveClip(target.clipId))
        is CanvasTransformTarget.TextClip -> onEvent(EditorEvent.RequestRemoveClip(target.clipId))
        CanvasTransformTarget.CaptionLayer -> onEvent(EditorEvent.ClearCaptions)
        is CanvasTransformTarget.NewsOverlay -> onEvent(EditorEvent.RemoveNewsOverlay(target.overlayId))
    }
}

private fun dispatchDoubleTapEdit(
    loaded: EditorUiState.Loaded,
    target: CanvasTransformTarget,
    onEvent: (EditorEvent) -> Unit,
) {
    when (target) {
        is CanvasTransformTarget.TextClip -> onEvent(EditorEvent.OpenEditText)
        CanvasTransformTarget.CaptionLayer -> onEvent(EditorEvent.OpenCaptions)
        is CanvasTransformTarget.NewsOverlay -> onEvent(EditorEvent.OpenNewsStudio)
        is CanvasTransformTarget.OverlayClip -> {
            val clip = loaded.clipFor(target.clipId)
            when {
                clip?.isMorphShape == true -> onEvent(EditorEvent.OpenEditMorphShape)
                clip?.isBrushStroke == true -> onEvent(EditorEvent.OpenEditBrushStroke)
                else -> onEvent(EditorEvent.OpenOverlayPosition)
            }
        }
    }
}

private fun commitTransformOverride(
    loaded: EditorUiState.Loaded,
    override: CanvasLiveOverride,
    onEvent: (EditorEvent) -> Unit,
) {
    when (val target = override.target) {
        is CanvasTransformTarget.OverlayClip -> {
            onEvent(
                EditorEvent.ApplyOverlayPosition(
                    centerX = override.centerX,
                    centerY = override.centerY,
                    widthFraction = override.sizeValue,
                    rotationDegrees = CanvasDirectManipulation.toClipRotationDegrees(override.rotationDegrees),
                ),
            )
        }
        is CanvasTransformTarget.TextClip -> {
            onEvent(
                EditorEvent.ApplyTextPosition(
                    centerX = override.centerX,
                    centerY = override.centerY,
                    widthFraction = override.sizeValue,
                    rotationDegrees = CanvasDirectManipulation.toClipRotationDegrees(override.rotationDegrees),
                ),
            )
        }
        CanvasTransformTarget.CaptionLayer -> {
            val curStyle = loaded.captionDocument?.style ?: return
            onEvent(
                EditorEvent.UpdateCaptionStyle(
                    curStyle.copy(
                        xFraction = override.centerX,
                        yFraction = override.centerY,
                        fontSizeScale = override.sizeValue,
                        rotationDegrees = override.rotationDegrees,
                    ),
                ),
            )
        }
        is CanvasTransformTarget.NewsOverlay -> {
            val curItem = loaded.project.newsOverlays.firstOrNull { it.id == target.overlayId } ?: return
            onEvent(
                EditorEvent.UpdateNewsOverlay(
                    curItem.copy(
                        motion = curItem.motion.copy(
                            anchorX = override.centerX,
                            anchorY = override.centerY,
                            scale = override.sizeValue,
                            rotationDegrees = override.rotationDegrees,
                        ),
                    ),
                ),
            )
        }
    }
}
