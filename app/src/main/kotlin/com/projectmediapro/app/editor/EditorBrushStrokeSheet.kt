package com.projectmediapro.app.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.projectmediapro.core.model.BrushDrawMode
import com.projectmediapro.core.model.BrushStrokeConfig
import com.projectmediapro.core.model.BrushStrokePath
import com.projectmediapro.core.model.BrushStrokePoint
import com.projectmediapro.core.model.BrushStyle
import com.projectmediapro.core.model.Clip
import kotlin.math.roundToInt

private val STUDIO_INK_SWATCHES = listOf(
    0xFFFF3B30L, // Studio Red
    0xFFFACC15L, // Highlighter Yellow
    0xFF38BDF8L, // Cyan Neon
    0xFF34D399L, // Mint Green
    0xFFF472B6L, // Hot Pink
    0xFFA78BFAL, // Violet
    0xFFF8FAFCL, // Pure White
    0xFF0F172AL, // Ink Black
)

@Composable
internal fun BrushStrokeSheet(
    existing: Clip?,
    canvasAspectRatio: Float = 16f / 9f,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val initial = existing?.brushStroke?.sanitized() ?: BrushStrokeConfig()
    var strokes by remember(existing?.id) { mutableStateOf(initial.strokes) }
    var activePoints by remember(existing?.id) { mutableStateOf<List<BrushStrokePoint>>(emptyList()) }
    var activeStyle by remember(existing?.id) {
        mutableStateOf(initial.strokes.lastOrNull()?.style ?: BrushStyle.MARKER)
    }
    var activeColorArgb by remember(existing?.id) {
        mutableLongStateOf(initial.strokes.lastOrNull()?.colorArgb ?: 0xFFFF3B30L)
    }
    var brushSize by remember(existing?.id) {
        mutableFloatStateOf(initial.strokes.lastOrNull()?.sizeFraction ?: 0.026f)
    }
    var smoothing by remember(existing?.id) {
        mutableFloatStateOf(initial.strokes.lastOrNull()?.smoothing ?: 0.68f)
    }
    var drawMode by remember(existing?.id) { mutableStateOf(initial.drawMode) }
    var drawDurationFrac by remember(existing?.id) { mutableFloatStateOf(initial.drawDurationFraction) }

    val renderer = remember { BrushStrokeCanvasRenderer() }

    val latestStyle by rememberUpdatedState(activeStyle)
    val latestColor by rememberUpdatedState(activeColorArgb)
    val latestSize by rememberUpdatedState(brushSize)
    val latestSmoothing by rememberUpdatedState(smoothing)

    var replayNonce by remember(existing?.id) { mutableIntStateOf(0) }
    var isReplayingDrawOn by remember(existing?.id) { mutableStateOf(false) }
    var previewElapsedMs by remember(existing?.id) { mutableLongStateOf(2_000L) }

    LaunchedEffect(replayNonce, drawMode, drawDurationFrac, activePoints.isEmpty()) {
        if (drawMode == BrushDrawMode.DRAW_ON && strokes.isNotEmpty() && activePoints.isEmpty() && replayNonce > 0) {
            isReplayingDrawOn = true
            val durationMs = 2_000L
            val startNanos = System.nanoTime()
            while (true) {
                val elapsed = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtMost(durationMs)
                previewElapsedMs = elapsed
                if (elapsed >= durationMs) break
                delay(16L)
            }
            isReplayingDrawOn = false
        } else {
            isReplayingDrawOn = false
            previewElapsedMs = 2_000L
        }
    }

    val committedConfig = remember(strokes, drawMode, drawDurationFrac, isReplayingDrawOn) {
        BrushStrokeConfig(
            strokes = strokes,
            drawMode = if (isReplayingDrawOn) BrushDrawMode.DRAW_ON else BrushDrawMode.STATIC,
            drawDurationFraction = drawDurationFrac,
        )
    }
    val activeStroke = remember(activePoints, activeStyle, activeColorArgb, brushSize, smoothing) {
        if (activePoints.isNotEmpty()) {
            BrushStrokePath(
                points = activePoints,
                style = activeStyle,
                colorArgb = activeColorArgb,
                sizeFraction = brushSize,
                opacity = 1f,
                smoothing = smoothing,
            )
        } else {
            null
        }
    }
    val padAspect = canvasAspectRatio.takeIf { it.isFinite() }?.coerceIn(0.5f, 2.5f) ?: (16f / 9f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(
            title = if (existing == null) "Smooth Ink Draw" else "Edit Ink Drawing",
            onDismiss = onDismiss,
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 260.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .aspectRatio(padAspect)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF0B0F17))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            val strokeStartNanos = System.nanoTime()
                            val startX = (down.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            val startY = (down.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                            val startPressure = down.pressure.takeIf { it.isFinite() && it > 0.01f }?.coerceIn(0.1f, 1f) ?: 0.55f
                            val livePts = ArrayList<BrushStrokePoint>(64)
                            livePts.add(BrushStrokePoint(startX, startY, 0f, startPressure))
                            activePoints = livePts.toList()

                            val pointerId = down.id
                            var finishedNormally = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    finishedNormally = true
                                    break
                                }
                                change.consume()
                                val tSec = ((System.nanoTime() - strokeStartNanos) / 1_000_000_000.0).toFloat().coerceAtLeast(0f)
                                val nx = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val ny = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val pressure = change.pressure.takeIf { it.isFinite() && it > 0.01f }?.coerceIn(0.1f, 1f) ?: 0.55f
                                if (livePts.size < BrushStrokePath.MAX_POINTS_PER_STROKE) {
                                    livePts.add(BrushStrokePoint(nx, ny, tSec, pressure))
                                    activePoints = livePts.toList()
                                }
                            }
                            if (finishedNormally && livePts.isNotEmpty() && strokes.size < BrushStrokeConfig.MAX_STROKES) {
                                strokes = strokes + BrushStrokePath(
                                    points = livePts.toList(),
                                    style = latestStyle,
                                    colorArgb = latestColor,
                                    sizeFraction = latestSize,
                                    opacity = 1f,
                                    smoothing = latestSmoothing,
                                )
                            }
                            activePoints = emptyList()
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (committedConfig.isEmpty && activeStroke == null) {
                    Text(
                        text = "Draw here with finger or stylus",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawIntoCanvas { canvas ->
                        if (!committedConfig.isEmpty) {
                            renderer.drawBrushConfig(
                                canvas = canvas.nativeCanvas,
                                config = committedConfig,
                                widthPx = size.width,
                                heightPx = size.height,
                                elapsedMs = if (isReplayingDrawOn) previewElapsedMs else 2_000L,
                                durationMs = 2_000L,
                                opacity = 1f,
                            )
                        }
                        if (activeStroke != null) {
                            renderer.drawActiveStroke(
                                canvas = canvas.nativeCanvas,
                                stroke = activeStroke,
                                widthPx = size.width,
                                heightPx = size.height,
                                opacity = 1f,
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { if (strokes.isNotEmpty()) strokes = strokes.dropLast(1) },
                enabled = strokes.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) {
                Text("Undo Stroke")
            }
            if (drawMode == BrushDrawMode.DRAW_ON) {
                OutlinedButton(
                    onClick = { replayNonce++ },
                    enabled = strokes.isNotEmpty() && activePoints.isEmpty(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (isReplayingDrawOn) "Playing..." else "Preview")
                }
            }
            OutlinedButton(
                onClick = { strokes = emptyList(); activePoints = emptyList() },
                enabled = strokes.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) {
                Text("Clear All")
            }
        }

        Text("Brush Style", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = BrushStyle.entries, key = { it.name }) { style ->
                FilterChip(
                    selected = activeStyle == style,
                    onClick = { activeStyle = style },
                    label = { Text(style.displayName) },
                )
            }
        }

        Text("Ink Color", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            items(items = STUDIO_INK_SWATCHES, key = { it }) { argb ->
                val isSelected = activeColorArgb == argb
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable { activeColorArgb = argb },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color(argb.toInt()))
                            .border(
                                width = if (isSelected) 3.dp else 1.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                shape = CircleShape,
                            ),
                    )
                }
            }
        }

        LabeledSlider(
            label = "Brush Size",
            valueText = "${(brushSize * 1000f).roundToInt()} px",
            value = brushSize,
            range = 0.006f..0.080f,
            onValueChange = { brushSize = it },
        )
        LabeledSlider(
            label = "Spring Stabilization",
            valueText = "${(smoothing * 100f).roundToInt()}%",
            value = smoothing,
            range = 0f..1f,
            onValueChange = { smoothing = it },
        )

        Text("Draw-On Animation", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = BrushDrawMode.entries, key = { it.name }) { mode ->
                FilterChip(
                    selected = drawMode == mode,
                    onClick = { drawMode = mode },
                    label = { Text(mode.displayName) },
                )
            }
        }
        if (drawMode != BrushDrawMode.STATIC) {
            LabeledSlider(
                label = "Reveal Duration",
                valueText = "${(drawDurationFrac * 100f).roundToInt()}% of clip",
                value = drawDurationFrac,
                range = 0.2f..1f,
                onValueChange = { drawDurationFrac = it },
            )
        }

        Spacer(modifier = Modifier.size(4.dp))
        Button(
            onClick = {
                val finalConfig = BrushStrokeConfig(
                    strokes = strokes,
                    drawMode = drawMode,
                    drawDurationFraction = drawDurationFrac,
                ).sanitized()
                if (!finalConfig.isEmpty) {
                    onEvent(EditorEvent.ApplyBrushStroke(config = finalConfig, clipId = existing?.id))
                }
            },
            enabled = strokes.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (existing == null) "Add Ink Overlay (${strokes.size})" else "Save Ink Overlay (${strokes.size})")
        }
    }
}
