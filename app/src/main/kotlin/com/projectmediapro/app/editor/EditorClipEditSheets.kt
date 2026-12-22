package com.projectmediapro.app.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectmediapro.core.designsystem.theme.MediaProTimecodeStyle
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipCrop
import com.projectmediapro.core.model.KeyframeEasing
import com.projectmediapro.core.model.KeyframeInterpolator
import com.projectmediapro.core.model.OverlayBlendMode
import com.projectmediapro.core.model.OverlayKeyframe
import com.projectmediapro.core.model.OverlayVisualStyle
import com.projectmediapro.core.model.RationalTime
import com.projectmediapro.core.model.SpeedRampPreset
import com.projectmediapro.core.model.TextFontFamily
import com.projectmediapro.core.model.TextOverlayStyle
import com.projectmediapro.core.model.TimeFormat
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.feature.captions.CaptionCanvasRenderer
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionLine
import com.projectmediapro.feature.captions.CaptionPresets
import com.projectmediapro.feature.captions.CaptionStyle
import com.projectmediapro.feature.captions.CaptionTemplateId
import com.projectmediapro.feature.captions.CaptionWord
import com.projectmediapro.feature.captions.LyricsPipelineMode
import com.projectmediapro.feature.captions.LyricsPresetRegistry
import com.projectmediapro.feature.captions.MotionLyricPhasePresets
import com.projectmediapro.feature.captions.MotionPackColorOverrides
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
internal fun TrimSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    if (clip.isStillImage) {
        StillImageDurationSheet(clip = clip, onEvent = onEvent, onDismiss = onDismiss)
        return
    }
    val minDur = TimelineSanitizer.MIN_CLIP_DURATION_MS
    val realSrcDur = TimelineSanitizer.effectiveSourceDurationMs(clip)
    val canTrim = realSrcDur >= minDur
    val sliderMax = realSrcDur.coerceAtLeast(minDur)
    var startMs by remember(clip.id) { mutableLongStateOf(TimelineSanitizer.effectiveTrimStartMs(clip)) }
    var endMs by remember(clip.id) { mutableLongStateOf(TimelineSanitizer.effectiveTrimEndMs(clip)) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(title = "Trim Clip", onDismiss = onDismiss)
        LabeledSlider("Start", TimeFormat.precise(startMs), startMs.toFloat(), 0f..sliderMax.toFloat()) {
            startMs = it.toLong().coerceAtMost((endMs - minDur).coerceAtLeast(0L))
        }
        LabeledSlider("End", TimeFormat.precise(endMs), endMs.toFloat(), 0f..sliderMax.toFloat()) {
            endMs = it.toLong().coerceAtLeast(startMs + minDur).coerceAtMost(sliderMax)
        }
        Button(
            onClick = { onEvent(EditorEvent.ApplyTrim(startMs, endMs)) },
            enabled = canTrim && (endMs - startMs) >= minDur,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Apply Trim")
        }
    }
}

@Composable
private fun StillImageDurationSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val minMs = TimelineSanitizer.MIN_CLIP_DURATION_MS
    val maxMs = TimelineSanitizer.MAX_STILL_IMAGE_DURATION_MS
    val initialMs = TimelineSanitizer.effectiveDurationMs(clip).coerceIn(minMs, maxMs)
    var durationMs by remember(clip.id) { mutableLongStateOf(initialMs) }
    var sliderMaxMs by remember(clip.id) {
        mutableLongStateOf(maxOf(60_000L, initialMs).coerceAtMost(maxMs))
    }
    var customSecondsText by remember(clip.id) {
        mutableStateOf(formatSecondsInput(initialMs))
    }

    fun updateDuration(nextMs: Long) {
        val clamped = nextMs.coerceIn(minMs, maxMs)
        durationMs = clamped
        if (clamped > sliderMaxMs) sliderMaxMs = clamped
        customSecondsText = formatSecondsInput(clamped)
    }

    val presets = remember { listOf(1_000L, 3_000L, 5_000L, 10_000L, 30_000L, 60_000L) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(title = "Photo Duration", onDismiss = onDismiss)
        LabeledSlider(
            label = "Duration",
            valueText = TimeFormat.precise(durationMs),
            value = durationMs.toFloat(),
            range = minMs.toFloat()..sliderMaxMs.toFloat(),
        ) { next ->
            val snapped = ((next.toLong() + 50L) / 100L) * 100L
            updateDuration(snapped)
        }
        LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(presets, key = { it }) { presetMs ->
                FilterChip(
                    selected = durationMs == presetMs,
                    onClick = { updateDuration(presetMs) },
                    label = { Text("${presetMs / 1_000L}s") },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            OutlinedButton(
                onClick = { updateDuration(durationMs - 5_000L) },
                modifier = Modifier.weight(1f),
            ) { Text("-5s") }
            OutlinedButton(
                onClick = { updateDuration(durationMs - 1_000L) },
                modifier = Modifier.weight(1f),
            ) { Text("-1s") }
            OutlinedButton(
                onClick = { updateDuration(durationMs + 1_000L) },
                modifier = Modifier.weight(1f),
            ) { Text("+1s") }
            OutlinedButton(
                onClick = { updateDuration(durationMs + 5_000L) },
                modifier = Modifier.weight(1f),
            ) { Text("+5s") }
        }
        OutlinedTextField(
            value = customSecondsText,
            onValueChange = { raw ->
                val filtered = raw.filter { it.isDigit() || it == '.' }
                if (filtered.count { it == '.' } <= 1) {
                    customSecondsText = filtered
                    val parsedSec = filtered.toDoubleOrNull()
                    if (parsedSec != null && parsedSec.isFinite()) {
                        val parsedMs = (parsedSec * 1_000.0).roundToLong()
                        when {
                            parsedMs in minMs..maxMs -> {
                                durationMs = parsedMs
                                if (parsedMs > sliderMaxMs) sliderMaxMs = parsedMs
                            }
                            parsedMs > maxMs -> {
                                updateDuration(maxMs)
                            }
                            // Allow partial below-min prefix like "0" or "0." while typing toward "0.5".
                            else -> Unit
                        }
                    }
                }
            },
            label = { Text("Exact seconds (0.5 - 3600)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = { onEvent(EditorEvent.SetStillImageDuration(clip.id, durationMs)) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Apply Duration (${TimeFormat.standard(durationMs)})")
        }
    }
}

private fun formatSecondsInput(ms: Long): String {
    val sec = ms / 1_000.0
    return if (ms % 1_000L == 0L) {
        (ms / 1_000L).toString()
    } else {
        String.format(Locale.US, "%.1f", sec)
    }
}

@Composable
internal fun SpeedSheet(
    clip: Clip,
    isOverlay: Boolean = false,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    var speed by remember(clip.id, clip.playbackSpeed) { mutableFloatStateOf(TimelineSanitizer.effectiveSpeed(clip)) }
    var ramp by remember(clip.id, clip.speedRamp) { mutableStateOf(if (isOverlay) SpeedRampPreset.NONE else clip.speedRamp) }
    var preservePitch by remember(clip.id, clip.preservePitch) { mutableStateOf(clip.preservePitch) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(title = "Speed & Ramp", onDismiss = onDismiss)
        LabeledSlider(
            label = "Playback Speed",
            valueText = String.format(Locale.US, "%.2fx", speed),
            value = speed,
            range = 0.1f..8.0f,
            onValueChange = { speed = it },
        )
        if (!isOverlay) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Preserve Pitch", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = if (preservePitch) "Keeps voice natural across speed changes" else "Off — tape-style speed-linked pitch sweep",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = preservePitch, onCheckedChange = { preservePitch = it })
            }
            Text("Speed Ramp Preset", style = MaterialTheme.typography.labelMedium)
            LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items = SpeedRampPreset.entries, key = { it.name }) { preset ->
                    FilterChip(
                        selected = ramp == preset,
                        onClick = { ramp = preset },
                        label = { Text(preset.name.replace('_', ' ')) },
                    )
                }
            }
        }
        Button(
            onClick = {
                onEvent(
                    EditorEvent.ApplySpeed(
                        speed = speed,
                        speedRamp = if (isOverlay) SpeedRampPreset.NONE else ramp,
                        preservePitch = if (isOverlay) true else preservePitch,
                    ),
                )
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Apply Speed")
        }
    }
}

@Composable
internal fun TransformSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    var rotation by remember(clip.id) { mutableIntStateOf(clip.rotationDegrees) }
    var flipH by remember(clip.id) { mutableStateOf(clip.flipHorizontal) }
    var flipV by remember(clip.id) { mutableStateOf(clip.flipVertical) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(title = "Transform", onDismiss = onDismiss)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (deg in listOf(0, 90, 180, 270)) {
                FilterChip(
                    selected = rotation == deg,
                    onClick = { rotation = deg },
                    label = { Text("${deg}°") },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Flip Horizontal")
            Switch(checked = flipH, onCheckedChange = { flipH = it })
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Flip Vertical")
            Switch(checked = flipV, onCheckedChange = { flipV = it })
        }
        Button(
            onClick = { onEvent(EditorEvent.ApplyTransform(rotation, flipH, flipV)) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Apply Transform")
        }
    }
}

@Composable
internal fun CropSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val init = clip.crop ?: ClipCrop()
    var left by remember(clip.id) { mutableFloatStateOf(init.left) }
    var top by remember(clip.id) { mutableFloatStateOf(init.top) }
    var right by remember(clip.id) { mutableFloatStateOf(init.right) }
    var bottom by remember(clip.id) { mutableFloatStateOf(init.bottom) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SheetHeaderRow(title = "Crop Clip", onDismiss = onDismiss)
        // Sub-ranges keep a >= ClipCrop.MIN_SPAN (0.2) window on both axes, matching the
        // sanitizer so nothing the user can apply gets silently widened on save.
        LabeledSlider("Left", "${(left * 100).roundToInt()}%", left, 0f..0.40f) { left = it }
        LabeledSlider("Right", "${(right * 100).roundToInt()}%", right, 0.60f..1f) { right = it }
        LabeledSlider("Top", "${(top * 100).roundToInt()}%", top, 0f..0.40f) { top = it }
        LabeledSlider("Bottom", "${(bottom * 100).roundToInt()}%", bottom, 0.60f..1f) { bottom = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { onEvent(EditorEvent.ApplyCrop(null)) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Reset")
            }
            Button(
                onClick = {
                    onEvent(
                        EditorEvent.ApplyCrop(
                            ClipCrop(left = left, top = top, right = right, bottom = bottom),
                        ),
                    )
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Apply Crop")
            }
        }
    }
}

@Composable
internal fun FreezeFrameSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val srcDur = TimelineSanitizer.effectiveSourceDurationMs(clip).coerceAtLeast(1_000L)
    var sourceMs by remember(clip.id) { mutableLongStateOf(TimelineSanitizer.effectiveTrimStartMs(clip)) }
    var durationMs by remember(clip.id) { mutableLongStateOf(2_000L) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(title = "Insert Freeze Frame", onDismiss = onDismiss)
        LabeledSlider("Frame Time", TimeFormat.precise(sourceMs), sourceMs.toFloat(), 0f..srcDur.toFloat()) {
            sourceMs = it.toLong()
        }
        LabeledSlider("Hold Duration", TimeFormat.standard(durationMs), durationMs.toFloat(), 500f..10_000f) {
            durationMs = it.toLong()
        }
        Button(
            onClick = { onEvent(EditorEvent.ApplyFreezeFrame(sourceMs, durationMs)) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Insert Freeze Frame")
        }
    }
}

@Composable
internal fun OverlayPositionSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val initStyle = clip.overlayStyle ?: OverlayVisualStyle()
    var cx by remember(clip.id, clip.overlayCenterX) { mutableFloatStateOf(clip.overlayCenterX) }
    var cy by remember(clip.id, clip.overlayCenterY) { mutableFloatStateOf(clip.overlayCenterY) }
    var wf by remember(clip.id, clip.overlayWidthFraction) { mutableFloatStateOf(clip.overlayWidthFraction) }
    var rotDeg by remember(clip.id, clip.rotationDegrees) {
        mutableFloatStateOf(RotationSliderMath.normalizeOverlayTextDegrees(clip.rotationDegrees.toFloat()).toFloat())
    }
    var opacity by remember(clip.id, clip.overlayStyle) { mutableFloatStateOf(initStyle.opacity) }
    var cornerRadius by remember(clip.id, clip.overlayStyle) { mutableFloatStateOf(initStyle.cornerRadiusFraction) }
    var borderWidth by remember(clip.id, clip.overlayStyle) { mutableFloatStateOf(initStyle.borderWidthFraction) }
    var blendMode by remember(clip.id, clip.overlayStyle) { mutableStateOf(initStyle.blendMode) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SheetHeaderRow(title = "Overlay Position & Style", onDismiss = onDismiss)
        LabeledSlider("Horizontal X", "${(cx * 100).roundToInt()}%", cx, 0.05f..0.95f) { cx = it }
        LabeledSlider("Vertical Y", "${(cy * 100).roundToInt()}%", cy, 0.05f..0.95f) { cy = it }
        LabeledSlider("Width", "${(wf * 100).roundToInt()}%", wf, 0.15f..1.0f) { wf = it }
        PrecisionSliderRow(
            label = "Rotation",
            value = rotDeg,
            defaultValue = 0f,
            range = 0f..359f,
            valueText = "${RotationSliderMath.normalizeOverlayTextDegrees(rotDeg)}°",
            displayMultiplier = 1f,
            valueUnitSuffix = "°",
            onValueChange = { rotDeg = it },
        )
        LabeledSlider("Opacity", "${(opacity * 100).roundToInt()}%", opacity, 0.05f..1.0f) { opacity = it }
        LabeledSlider("Corner Radius", "${(cornerRadius * 100).roundToInt()}%", cornerRadius, 0f..0.5f) { cornerRadius = it }
        LabeledSlider("Border Width", "${(borderWidth * 100).roundToInt()}%", borderWidth, 0f..0.1f) { borderWidth = it }
        Text("Blend Mode", style = MaterialTheme.typography.labelMedium)
        LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = OverlayBlendMode.entries, key = { it.name }) { mode ->
                FilterChip(
                    selected = blendMode == mode,
                    onClick = { blendMode = mode },
                    label = { Text(mode.name) },
                )
            }
        }
        Button(
            onClick = {
                val updatedStyle = initStyle.copy(
                    opacity = opacity,
                    cornerRadiusFraction = cornerRadius,
                    borderWidthFraction = borderWidth,
                    blendMode = blendMode,
                ).takeUnless { it.isIdentity }
                onEvent(
                    EditorEvent.ApplyOverlayPosition(
                        centerX = cx,
                        centerY = cy,
                        widthFraction = wf,
                        style = updatedStyle,
                        rotationDegrees = RotationSliderMath.normalizeOverlayTextDegrees(rotDeg),
                    ),
                )
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Apply Position & Style")
        }
    }
}

@Composable
internal fun OverlayTimingSheet(
    clip: Clip,
    projectDurationMs: Long,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val minDur = TimelineSanitizer.MIN_CLIP_DURATION_MS
    var startMs by remember(clip.id) { mutableLongStateOf(clip.startTimeMs.coerceAtLeast(0L)) }
    var durMs by remember(clip.id) { mutableLongStateOf(TimelineSanitizer.effectiveDurationMs(clip).coerceAtLeast(minDur)) }
    val maxStart = maxOf(projectDurationMs, startMs, 10_000L)
    val maxDur = maxOf(projectDurationMs, durMs, 10_000L)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SheetHeaderRow(title = "Overlay Timing", onDismiss = onDismiss)
        LabeledSlider("Start", TimeFormat.standard(startMs), startMs.toFloat(), 0f..maxStart.toFloat()) {
            startMs = it.toLong()
        }
        LabeledSlider("Duration", TimeFormat.standard(durMs), durMs.toFloat(), minDur.toFloat()..maxDur.toFloat()) {
            durMs = it.toLong().coerceAtLeast(minDur)
        }
        Button(
            onClick = { onEvent(EditorEvent.ApplyOverlayTiming(startMs, durMs)) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Apply Timing")
        }
    }
}

@Composable
internal fun TextEditSheet(
    existing: Clip?,
    customFontPaths: List<String> = emptyList(),
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val initStyle = existing?.textStyle ?: TextOverlayStyle()
    var text by remember(existing?.id) { mutableStateOf(existing?.textContent.orEmpty()) }
    var fontSize by remember(existing?.id) { mutableFloatStateOf(initStyle.fontSizeSp) }
    var textColorArgb by remember(existing?.id) { mutableLongStateOf(initStyle.textColorArgb) }
    var fontFamily by remember(existing?.id) { mutableStateOf(initStyle.fontFamily) }
    var customFontPath by remember(existing?.id) { mutableStateOf(initStyle.customFontPath) }
    var previousFontPaths by remember(existing?.id) { mutableStateOf(customFontPaths) }
    LaunchedEffect(customFontPaths) {
        val newlyAdded = customFontPaths.firstOrNull { it !in previousFontPaths }
        if (newlyAdded != null) {
            customFontPath = newlyAdded
        }
        previousFontPaths = customFontPaths
    }
    var isBold by remember(existing?.id) { mutableStateOf(initStyle.isBold) }
    var isItalic by remember(existing?.id) { mutableStateOf(initStyle.isItalic) }
    var hasBackground by remember(existing?.id) { mutableStateOf(initStyle.hasBackground) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(title = if (existing == null) "Add Text" else "Edit Text", onDismiss = onDismiss)
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Text content") },
            modifier = Modifier.fillMaxWidth(),
        )
        LabeledSlider("Font Size", "${fontSize.roundToInt()} sp", fontSize, 14f..48f) { fontSize = it }
        val textPalette = remember {
            listOf(
                "White" to 0xFFFFFFFFL,
                "Gold" to 0xFFFACC15L,
                "Cyan" to 0xFF38BDF8L,
                "Rose" to 0xFFFB7185L,
                "Black" to 0xFF000000L,
            )
        }
        LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = textPalette, key = { it.first }) { (label, argb) ->
                FilterChip(
                    selected = textColorArgb == argb,
                    onClick = { textColorArgb = argb },
                    label = { Text(label) },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = isBold, onClick = { isBold = !isBold }, label = { Text("Bold") })
            FilterChip(selected = isItalic, onClick = { isItalic = !isItalic }, label = { Text("Italic") })
            FilterChip(selected = hasBackground, onClick = { hasBackground = !hasBackground }, label = { Text("Pill BG") })
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Font", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { onEvent(EditorEvent.RequestImportCustomFont) }) {
                Text("Import .ttf / .otf")
            }
        }
        LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = TextFontFamily.entries, key = { "builtin_${it.name}" }) { fam ->
                val famLabel = when (fam) {
                    TextFontFamily.SANS -> "Sans"
                    TextFontFamily.SERIF -> "Serif"
                    TextFontFamily.MONOSPACE -> "Mono"
                    TextFontFamily.CONDENSED -> "Condensed"
                }
                FilterChip(
                    selected = customFontPath == null && fontFamily == fam,
                    onClick = {
                        fontFamily = fam
                        customFontPath = null
                    },
                    label = { Text(famLabel) },
                )
            }
            items(items = customFontPaths, key = { "custom_$it" }) { path ->
                val displayName = remember(path) { java.io.File(path).nameWithoutExtension.ifBlank { "Custom" } }
                FilterChip(
                    selected = customFontPath == path,
                    onClick = { customFontPath = path },
                    label = { Text(displayName) },
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                if (customFontPath == path) customFontPath = null
                                onEvent(EditorEvent.DeleteCustomFont(path))
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Delete font", modifier = Modifier.size(16.dp))
                        }
                    },
                )
            }
        }
        Button(
            onClick = {
                val updatedStyle = initStyle.copy(
                    fontFamily = fontFamily,
                    customFontPath = customFontPath,
                    textSizeFraction = (fontSize / 360f).coerceIn(
                        TextOverlayStyle.MIN_TEXT_SIZE_FRACTION,
                        TextOverlayStyle.MAX_TEXT_SIZE_FRACTION,
                    ),
                    textColorArgb = textColorArgb,
                    isBold = isBold,
                    isItalic = isItalic,
                    hasBackground = hasBackground,
                )
                onEvent(EditorEvent.ApplyText(text.trim(), updatedStyle, clipId = existing?.id))
            },
            enabled = text.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (existing == null) "Add Text" else "Save Text")
        }
    }
}

@Composable
internal fun TextPositionSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    var cx by remember(clip.id, clip.overlayCenterX) { mutableFloatStateOf(clip.overlayCenterX) }
    var cy by remember(clip.id, clip.overlayCenterY) { mutableFloatStateOf(clip.overlayCenterY) }
    var wf by remember(clip.id, clip.overlayWidthFraction) { mutableFloatStateOf(clip.overlayWidthFraction) }
    var rotDeg by remember(clip.id, clip.rotationDegrees) {
        mutableFloatStateOf(RotationSliderMath.normalizeOverlayTextDegrees(clip.rotationDegrees.toFloat()).toFloat())
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SheetHeaderRow(title = "Text Position", onDismiss = onDismiss)
        LabeledSlider("Horizontal X", "${(cx * 100).roundToInt()}%", cx, 0.05f..0.95f) { cx = it }
        LabeledSlider("Vertical Y", "${(cy * 100).roundToInt()}%", cy, 0.05f..0.95f) { cy = it }
        LabeledSlider("Width", "${(wf * 100).roundToInt()}%", wf, 0.2f..1.0f) { wf = it }
        PrecisionSliderRow(
            label = "Rotation",
            value = rotDeg,
            defaultValue = 0f,
            range = 0f..359f,
            valueText = "${RotationSliderMath.normalizeOverlayTextDegrees(rotDeg)}°",
            displayMultiplier = 1f,
            valueUnitSuffix = "°",
            onValueChange = { rotDeg = it },
        )
        Button(
            onClick = {
                onEvent(
                    EditorEvent.ApplyTextPosition(
                        centerX = cx,
                        centerY = cy,
                        widthFraction = wf,
                        rotationDegrees = RotationSliderMath.normalizeOverlayTextDegrees(rotDeg),
                    ),
                )
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Apply Position")
        }
    }
}

@Composable
internal fun TextTimingSheet(
    clip: Clip,
    projectDurationMs: Long,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val minDur = TimelineSanitizer.MIN_CLIP_DURATION_MS
    var startMs by remember(clip.id) { mutableLongStateOf(clip.startTimeMs.coerceAtLeast(0L)) }
    var durMs by remember(clip.id) { mutableLongStateOf(TimelineSanitizer.effectiveDurationMs(clip).coerceAtLeast(minDur)) }
    val maxStart = maxOf(projectDurationMs, startMs, 10_000L)
    val maxDur = maxOf(projectDurationMs, durMs, 10_000L)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SheetHeaderRow(title = "Text Timing", onDismiss = onDismiss)
        LabeledSlider("Start", TimeFormat.standard(startMs), startMs.toFloat(), 0f..maxStart.toFloat()) {
            startMs = it.toLong()
        }
        LabeledSlider("Duration", TimeFormat.standard(durMs), durMs.toFloat(), minDur.toFloat()..maxDur.toFloat()) {
            durMs = it.toLong().coerceAtLeast(minDur)
        }
        Button(
            onClick = { onEvent(EditorEvent.ApplyTextTiming(startMs, durMs)) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Apply Timing")
        }
    }
}

@Composable
internal fun KeyframesSheet(
    clip: Clip,
    playheadFlow: StateFlow<Long>,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val playheadMs by playheadFlow.collectAsStateWithLifecycle()
    val existing = clip.keyframes
    val clipDurMs = TimelineSanitizer.effectiveDurationMs(clip).coerceAtLeast(1L)
    val clipDurRational = remember(clipDurMs) { RationalTime.fromMilliseconds(clipDurMs) }
    val normalizedExisting = remember(existing, clipDurMs) {
        existing.map { kf ->
            val resolvedOffsetMs = if (kf.timeOffsetMs == 0L && kf.timeFraction > 0f) {
                (kf.timeFraction * clipDurMs.toFloat()).roundToLong().coerceIn(0L, clipDurMs)
            } else {
                kf.timeOffsetMs.coerceIn(0L, clipDurMs)
            }
            val resolvedFraction = if (resolvedOffsetMs > 0L) {
                RationalTime.fromMilliseconds(resolvedOffsetMs).toFractionOf(clipDurRational).coerceIn(0f, 1f)
            } else {
                kf.timeFraction.coerceIn(0f, 1f)
            }
            kf.copy(timeFraction = resolvedFraction, timeOffsetMs = resolvedOffsetMs)
        }.sortedBy { it.timeOffsetMs }
    }
    val liveLocalOffsetMs = (playheadMs - clip.startTimeMs.coerceAtLeast(0L)).coerceIn(0L, clipDurMs)
    var selectedIndex by remember(clip.id) { mutableStateOf<Int?>(null) }
    // Snapshot playhead offset so live playback ticks never wipe unsaved slider edits.
    var draftOffsetMs by remember(clip.id) { mutableLongStateOf(liveLocalOffsetMs) }
    val safeSelectedIndex = selectedIndex?.takeIf { it in normalizedExisting.indices }
    val editingFrame = safeSelectedIndex?.let { normalizedExisting[it] }
    val activeOffsetMs = editingFrame?.timeOffsetMs ?: draftOffsetMs.coerceIn(0L, clipDurMs)

    var centerX by remember(clip.id, safeSelectedIndex, activeOffsetMs) {
        mutableFloatStateOf(editingFrame?.centerX ?: clip.overlayCenterX)
    }
    var centerY by remember(clip.id, safeSelectedIndex, activeOffsetMs) {
        mutableFloatStateOf(editingFrame?.centerY ?: clip.overlayCenterY)
    }
    var scale by remember(clip.id, safeSelectedIndex, activeOffsetMs) {
        mutableFloatStateOf(editingFrame?.scale ?: 1f)
    }
    var rotationDegrees by remember(clip.id, safeSelectedIndex, activeOffsetMs) {
        mutableFloatStateOf(editingFrame?.rotationDegrees ?: 0f)
    }
    var opacity by remember(clip.id, safeSelectedIndex, activeOffsetMs) {
        mutableFloatStateOf(editingFrame?.opacity ?: 1f)
    }
    var easing by remember(clip.id, safeSelectedIndex, activeOffsetMs) {
        mutableStateOf(editingFrame?.easing ?: KeyframeEasing.EASE_IN_OUT)
    }
    var bezierX1 by remember(clip.id, safeSelectedIndex, activeOffsetMs) {
        mutableFloatStateOf(editingFrame?.bezierX1 ?: 0.25f)
    }
    var bezierY1 by remember(clip.id, safeSelectedIndex, activeOffsetMs) {
        mutableFloatStateOf(editingFrame?.bezierY1 ?: 0.1f)
    }
    var bezierX2 by remember(clip.id, safeSelectedIndex, activeOffsetMs) {
        mutableFloatStateOf(editingFrame?.bezierX2 ?: 0.25f)
    }
    var bezierY2 by remember(clip.id, safeSelectedIndex, activeOffsetMs) {
        mutableFloatStateOf(editingFrame?.bezierY2 ?: 1.0f)
    }

    val canAddOrUpdate = normalizedExisting.size < OverlayKeyframe.MAX_KEYFRAMES_PER_CLIP ||
        editingFrame != null

    val previewCurveFrame = OverlayKeyframe(
        easing = easing,
        bezierX1 = bezierX1,
        bezierY1 = bezierY1,
        bezierX2 = bezierX2,
        bezierY2 = bezierY2,
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(
            title = "Keyframes (${existing.size}/${OverlayKeyframe.MAX_KEYFRAMES_PER_CLIP})",
            onDismiss = onDismiss,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (editingFrame != null) {
                    "Editing #${(safeSelectedIndex ?: 0) + 1} at ${TimeFormat.precise(activeOffsetMs)}"
                } else {
                    "New point at ${TimeFormat.precise(activeOffsetMs)}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = {
                    selectedIndex = null
                    draftOffsetMs = liveLocalOffsetMs
                },
            ) {
                Text("Use Playhead")
            }
        }

        if (normalizedExisting.isNotEmpty()) {
            val indexedKeyframes = remember(normalizedExisting) { normalizedExisting.withIndex().toList() }
            LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items = indexedKeyframes, key = { (idx, kf) -> "${idx}_${kf.timeOffsetMs}" }) { (idx, kf) ->
                    FilterChip(
                        selected = safeSelectedIndex == idx,
                        onClick = { selectedIndex = idx },
                        label = { Text("#${idx + 1} ${TimeFormat.precise(kf.timeOffsetMs)}") },
                    )
                }
            }
        }

        LabeledSlider("Position X", "${(centerX * 100).roundToInt()}%", centerX, 0f..1f) { centerX = it }
        LabeledSlider("Position Y", "${(centerY * 100).roundToInt()}%", centerY, 0f..1f) { centerY = it }
        LabeledSlider(
            label = "Scale",
            valueText = String.format(Locale.US, "%.2fx", scale),
            value = scale,
            range = OverlayKeyframe.MIN_SCALE..OverlayKeyframe.MAX_SCALE,
        ) { scale = it }
        LabeledSlider(
            label = "Rotation",
            valueText = "${rotationDegrees.roundToInt()}°",
            value = rotationDegrees,
            range = OverlayKeyframe.MIN_ROTATION_DEG..OverlayKeyframe.MAX_ROTATION_DEG,
        ) { rotationDegrees = it }
        LabeledSlider("Opacity", "${(opacity * 100).roundToInt()}%", opacity, 0f..1f) { opacity = it }

        Text("Easing Curve", style = MaterialTheme.typography.labelMedium)
        LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = KeyframeEasing.entries, key = { it.name }) { mode ->
                val label = when (mode) {
                    KeyframeEasing.LINEAR -> "Linear"
                    KeyframeEasing.EASE_IN -> "Ease In"
                    KeyframeEasing.EASE_OUT -> "Ease Out"
                    KeyframeEasing.EASE_IN_OUT -> "Smooth"
                    KeyframeEasing.CUBIC_BEZIER -> "Custom Bezier"
                }
                FilterChip(
                    selected = easing == mode,
                    onClick = { easing = mode },
                    label = { Text(label) },
                )
            }
        }

        val curveColor = MaterialTheme.colorScheme.primary
        val handleColor = MaterialTheme.colorScheme.tertiary
        val gridColor = MaterialTheme.colorScheme.outlineVariant
        val bgColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        var draggingHandle by remember(clip.id, safeSelectedIndex, activeOffsetMs) { mutableIntStateOf(0) } // 0 = none, 1 = P1, 2 = P2
        val latestX1 by rememberUpdatedState(bezierX1)
        val latestY1 by rememberUpdatedState(bezierY1)
        val latestX2 by rememberUpdatedState(bezierX2)
        val latestY2 by rememberUpdatedState(bezierY2)
        val latestEasing by rememberUpdatedState(easing)
        val curveDensity = LocalDensity.current
        val curvePadXPx = with(curveDensity) { 14.dp.toPx() }
        val curvePadYPx = with(curveDensity) { 12.dp.toPx() }
        val curveHitRadiusPx = with(curveDensity) { 28.dp.toPx() }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(176.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(bgColor)
                .pointerInput(clip.id, safeSelectedIndex, activeOffsetMs, curvePadXPx, curvePadYPx, curveHitRadiusPx) {
                    val padX = curvePadXPx
                    val padY = curvePadYPx
                    val yMin = -1.5f
                    val yMax = 1.5f
                    val ySpan = yMax - yMin
                    fun handleScreen(nx: Float, ny: Float, w: Float, h: Float): Offset {
                        val pw = (w - padX * 2f).coerceAtLeast(1f)
                        val ph = (h - padY * 2f).coerceAtLeast(1f)
                        val normY = ((ny.coerceIn(yMin, yMax) - yMin) / ySpan).coerceIn(0f, 1f)
                        return Offset(padX + nx.coerceIn(0f, 1f) * pw, padY + (1f - normY) * ph)
                    }
                    detectDragGestures(
                        onDragStart = { start ->
                            val w = size.width.toFloat()
                            val h = size.height.toFloat()
                            val p1 = handleScreen(latestX1, latestY1, w, h)
                            val p2 = handleScreen(latestX2, latestY2, w, h)
                            val d1 = (p1 - start).getDistance()
                            val d2 = (p2 - start).getDistance()
                            val pick = when {
                                d1 <= d2 && d1 <= curveHitRadiusPx -> 1
                                d2 < d1 && d2 <= curveHitRadiusPx -> 2
                                else -> 0
                            }
                            if (pick != 0) {
                                if (latestEasing != KeyframeEasing.CUBIC_BEZIER) {
                                    easing = KeyframeEasing.CUBIC_BEZIER
                                }
                                draggingHandle = pick
                            }
                        },
                        onDragEnd = { draggingHandle = 0 },
                        onDragCancel = { draggingHandle = 0 },
                        onDrag = { change, dragAmount ->
                            val active = draggingHandle
                            if (active != 0) {
                                change.consume()
                                val pw = (size.width - padX * 2f).coerceAtLeast(1f)
                                val ph = (size.height - padY * 2f).coerceAtLeast(1f)
                                val dx = dragAmount.x / pw
                                val dy = -(dragAmount.y / ph) * ySpan
                                if (active == 1) {
                                    bezierX1 = (bezierX1 + dx).coerceIn(0f, 1f)
                                    bezierY1 = (bezierY1 + dy).coerceIn(yMin, yMax)
                                } else {
                                    bezierX2 = (bezierX2 + dx).coerceIn(0f, 1f)
                                    bezierY2 = (bezierY2 + dy).coerceIn(yMin, yMax)
                                }
                            }
                        },
                    )
                },
        ) {
            val padX = curvePadXPx
            val padY = curvePadYPx
            val plotW = (size.width - padX * 2f).coerceAtLeast(1f)
            val plotH = (size.height - padY * 2f).coerceAtLeast(1f)
            // Map full [-1.5, 1.5] overshoot/undershoot range cleanly inside the Canvas bounds.
            val yMin = -1.5f
            val yMax = 1.5f
            val ySpan = yMax - yMin
            fun toScreen(nx: Float, ny: Float): Offset {
                val normY = ((ny.coerceIn(yMin, yMax) - yMin) / ySpan).coerceIn(0f, 1f)
                return Offset(
                    x = padX + nx.coerceIn(0f, 1f) * plotW,
                    y = padY + (1f - normY) * plotH,
                )
            }

            // Subtle 25/50/75% gridlines + 0.0 and 1.0 baselines + linear diagonal
            for (g in listOf(0.25f, 0.5f, 0.75f)) {
                drawLine(gridColor.copy(alpha = 0.25f), toScreen(g, 0f), toScreen(g, 1f), strokeWidth = 1f)
                drawLine(gridColor.copy(alpha = 0.25f), toScreen(0f, g), toScreen(1f, g), strokeWidth = 1f)
            }
            drawLine(gridColor, toScreen(0f, 0f), toScreen(1f, 0f), strokeWidth = 1.5f)
            drawLine(gridColor, toScreen(0f, 1f), toScreen(1f, 1f), strokeWidth = 1.5f)
            drawLine(gridColor.copy(alpha = 0.6f), toScreen(0f, 0f), toScreen(1f, 1f), strokeWidth = 1.5f)

            val steps = 48
            val path = Path()
            for (i in 0..steps) {
                val t = i.toFloat() / steps.toFloat()
                val y = KeyframeInterpolator.applyEasing(t, previewCurveFrame)
                val pt = toScreen(t, y)
                if (i == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
            }
            drawPath(
                path = path,
                color = curveColor,
                style = Stroke(width = 4.5f, cap = StrokeCap.Round),
            )

            val p0 = toScreen(0f, 0f)
            val p3 = toScreen(1f, 1f)
            drawCircle(curveColor, radius = 5f, center = p0)
            drawCircle(curveColor, radius = 5f, center = p3)

            if (easing == KeyframeEasing.CUBIC_BEZIER) {
                val p1 = toScreen(bezierX1, bezierY1)
                val p2 = toScreen(bezierX2, bezierY2)
                drawLine(handleColor.copy(alpha = 0.75f), p0, p1, strokeWidth = 2.2f)
                drawLine(handleColor.copy(alpha = 0.75f), p3, p2, strokeWidth = 2.2f)
                if (draggingHandle == 1) {
                    drawCircle(handleColor.copy(alpha = 0.30f), radius = 18f, center = p1)
                }
                if (draggingHandle == 2) {
                    drawCircle(handleColor.copy(alpha = 0.30f), radius = 18f, center = p2)
                }
                drawCircle(handleColor, radius = 9f, center = p1)
                drawCircle(handleColor, radius = 9f, center = p2)
            }
        }

        if (easing == KeyframeEasing.CUBIC_BEZIER) {
            Text(
                text = String.format(
                    Locale.US,
                    "Drag P1 (%.2f, %.2f) or P2 (%.2f, %.2f) on the curve",
                    bezierX1, bezierY1, bezierX2, bezierY2,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val bezierPresets = remember {
                listOf(
                    "Reset" to floatArrayOf(0.25f, 0.1f, 0.25f, 1.0f),
                    "Snappy" to floatArrayOf(0.16f, 1.0f, 0.30f, 1.0f),
                    "Pop" to floatArrayOf(0.34f, 1.45f, 0.64f, 1.0f),
                    "Anticipate" to floatArrayOf(0.36f, -0.45f, 0.66f, 1.0f),
                    "Whip" to floatArrayOf(0.85f, 0.0f, 0.15f, 1.0f),
                    "Expo Out" to floatArrayOf(0.16f, 1.0f, 0.22f, 1.0f),
                    "Slow-Mo" to floatArrayOf(0.70f, 0.0f, 0.30f, 1.0f),
                )
            }
            LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items = bezierPresets, key = { it.first }) { (label, pts) ->
                    FilterChip(
                        selected = kotlin.math.abs(bezierX1 - pts[0]) < 0.02f &&
                            kotlin.math.abs(bezierY1 - pts[1]) < 0.02f &&
                            kotlin.math.abs(bezierX2 - pts[2]) < 0.02f &&
                            kotlin.math.abs(bezierY2 - pts[3]) < 0.02f,
                        onClick = {
                            bezierX1 = pts[0]
                            bezierY1 = pts[1]
                            bezierX2 = pts[2]
                            bezierY2 = pts[3]
                        },
                        label = { Text(label) },
                    )
                }
            }
            LabeledSlider("P1 X", String.format(Locale.US, "%.2f", bezierX1), bezierX1, 0f..1f) { bezierX1 = it }
            LabeledSlider("P1 Y", String.format(Locale.US, "%.2f", bezierY1), bezierY1, -1.5f..1.5f) { bezierY1 = it }
            LabeledSlider("P2 X", String.format(Locale.US, "%.2f", bezierX2), bezierX2, 0f..1f) { bezierX2 = it }
            LabeledSlider("P2 Y", String.format(Locale.US, "%.2f", bezierY2), bezierY2, -1.5f..1.5f) { bezierY2 = it }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            if (safeSelectedIndex != null) {
                IconButton(
                    onClick = {
                        val remaining = normalizedExisting.filterIndexed { idx, _ -> idx != safeSelectedIndex }
                        selectedIndex = null
                        onEvent(EditorEvent.ApplyKeyframes(remaining))
                    },
                ) {
                    Icon(imageVector = Icons.Rounded.Delete, contentDescription = "Delete keyframe")
                }
            }
            OutlinedButton(
                onClick = {
                    selectedIndex = null
                    onEvent(EditorEvent.ApplyKeyframes(emptyList()))
                },
                enabled = existing.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text("Clear All", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Button(
                onClick = {
                    val fraction = RationalTime.fromMilliseconds(activeOffsetMs)
                        .toFractionOf(clipDurRational)
                        .coerceIn(0f, 1f)
                    val updatedFrame = OverlayKeyframe(
                        timeFraction = fraction,
                        timeOffsetMs = activeOffsetMs,
                        centerX = centerX,
                        centerY = centerY,
                        scale = scale,
                        rotationDegrees = rotationDegrees,
                        opacity = opacity,
                        easing = easing,
                        bezierX1 = bezierX1,
                        bezierY1 = bezierY1,
                        bezierX2 = bezierX2,
                        bezierY2 = bezierY2,
                    )
                    val baseList = if (safeSelectedIndex != null) {
                        normalizedExisting.filterIndexed { idx, _ -> idx != safeSelectedIndex }
                    } else {
                        normalizedExisting.filterNot { it.timeOffsetMs == activeOffsetMs }
                    }
                    val next = (baseList + updatedFrame).sortedBy { it.timeOffsetMs }
                    onEvent(EditorEvent.ApplyKeyframes(next))
                },
                enabled = canAddOrUpdate,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = if (editingFrame != null) "Update Point" else "Add Keyframe",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Offline Captions & Kinetic Lyric Templates sheet:
 * - Live visual style preview canvas rendered with [CaptionCanvasRenderer] (always visible).
 * - Rich visual template cards showing each template's colors and look.
 * - Style customization (size, vertical position, uppercase, debounced sync offset).
 * - Full scrollable timestamped transcript (`0.0s`, etc.) with tap-to-seek and inline word editing.
 */
@Composable
internal fun CaptionsSheet(
    loaded: EditorUiState.Loaded,
    onEvent: (EditorEvent) -> Unit,
    onImportSrt: () -> Unit,
    onDismiss: () -> Unit,
) {
    val doc = loaded.captionDocument
    val activeStyle = doc?.style ?: CaptionStyle()
    var scriptInput by rememberSaveable { mutableStateOf("") }
    var selectedModeName by rememberSaveable { mutableStateOf(LyricsPipelineMode.CAPTIONS_SPEECH.name) }
    val selectedMode = LyricsPipelineMode.entries.firstOrNull { it.name == selectedModeName }
        ?: LyricsPipelineMode.CAPTIONS_SPEECH
    var selectedLanguageHint by rememberSaveable { mutableStateOf("en") }
    val committedOffsetMs = ((doc?.globalOffsetUs ?: 0L) / 1_000L).toFloat()
    var localOffsetMs by remember(doc?.globalOffsetUs) { mutableFloatStateOf(committedOffsetMs) }
    var localFontScale by remember(activeStyle.fontSizeScale) { mutableFloatStateOf(activeStyle.fontSizeScale) }
    var localXFraction by remember(activeStyle.xFraction) { mutableFloatStateOf(activeStyle.xFraction) }
    var localYFraction by remember(activeStyle.yFraction) { mutableFloatStateOf(activeStyle.yFraction) }
    var editingLine by remember { mutableStateOf<CaptionLine?>(null) }

    val sheetContext = LocalContext.current
    val previewRenderer = remember(sheetContext) { CaptionCanvasRenderer(File(sheetContext.filesDir, "fonts")) }
    DisposableEffect(previewRenderer) {
        onDispose { previewRenderer.release() }
    }
    LaunchedEffect(activeStyle, loaded.project.lyricDanceSettings) {
        previewRenderer.updateDanceSettings(loaded.project.lyricDanceSettings)
        previewRenderer.updateDocument(buildSampleCaptionPreviewDoc(activeStyle))
    }
    val previewRevision by previewRenderer.revision.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(title = "Offline Captions & Lyrics", onDismiss = onDismiss)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            FilterChip(
                selected = selectedMode == LyricsPipelineMode.CAPTIONS_SPEECH,
                onClick = { selectedModeName = LyricsPipelineMode.CAPTIONS_SPEECH.name },
                label = { Text("Speech Captions", maxLines = 2) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            )
            FilterChip(
                selected = selectedMode != LyricsPipelineMode.CAPTIONS_SPEECH,
                onClick = { selectedModeName = LyricsPipelineMode.LYRICS_AUTO.name },
                label = { Text("Music Lyrics", maxLines = 2) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            )
        }

        if (selectedMode != LyricsPipelineMode.CAPTIONS_SPEECH) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                FilterChip(
                    selected = selectedLanguageHint == "en",
                    onClick = { selectedLanguageHint = "en" },
                    label = { Text("English", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                )
                FilterChip(
                    selected = selectedLanguageHint == "auto",
                    onClick = { selectedLanguageHint = "auto" },
                    label = { Text("Auto (1600+)", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                )
            }
        }

        OutlinedTextField(
            value = scriptInput,
            onValueChange = { scriptInput = it },
            label = {
                Text(
                    if (selectedMode == LyricsPipelineMode.CAPTIONS_SPEECH) {
                        "Optional script for speech alignment"
                    } else {
                        "Paste song lyrics for word-locked sync (optional)"
                    },
                )
            },
            modifier = Modifier.fillMaxWidth(),
            maxLines = 4,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    val script = scriptInput.takeIf { it.isNotBlank() }
                    val effectiveMode = if (selectedMode == LyricsPipelineMode.CAPTIONS_SPEECH) {
                        LyricsPipelineMode.CAPTIONS_SPEECH
                    } else if (script != null) {
                        LyricsPipelineMode.LYRICS_PASTED_SYNC
                    } else {
                        LyricsPipelineMode.LYRICS_AUTO
                    }
                    onEvent(
                        EditorEvent.GenerateCaptions(
                            providedScript = script,
                            mode = effectiveMode,
                            languageHint = if (selectedMode == LyricsPipelineMode.CAPTIONS_SPEECH) "auto" else selectedLanguageHint,
                        ),
                    )
                },
                enabled = !loaded.isTranscribingCaptions,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) {
                if (loaded.isTranscribingCaptions) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(
                    if (selectedMode == LyricsPipelineMode.CAPTIONS_SPEECH) {
                        "Generate Captions"
                    } else {
                        "Sync Lyrics"
                    },
                )
            }
            OutlinedButton(
                onClick = onImportSrt,
                enabled = !loaded.isTranscribingCaptions,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) {
                Text("Import LRC / SRT")
            }
        }

        if (doc == null || doc.lines.isEmpty() || (selectedMode != LyricsPipelineMode.CAPTIONS_SPEECH && selectedLanguageHint == "en")) {
            Surface(
                color = Color(0xFF151C2C),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = if (selectedMode == LyricsPipelineMode.CAPTIONS_SPEECH) {
                        "Captions Mode uses offline Sherpa-ONNX (Parakeet EN or Omnilingual 1,600+ in Settings). You can also paste a script above or tap Import LRC / SRT."
                    } else {
                        "Lyrics Mode uses offline sherpa-onnx models. For English songs, download Parakeet EN (highest accuracy) in Settings → Offline Lyrics AI Models, or paste lyrics above (Omnilingual 1600+ has no language lock and can drift on loud instrumentals)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFCBD5E1),
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        // Live Visual Caption Style Preview Stage
        Text("Caption Style Preview", style = MaterialTheme.typography.labelMedium)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(112.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF0F172A), Color(0xFF1E293B), Color(0xFF090D16)),
                    ),
                )
                .border(1.dp, Color(0xFF334155), RoundedCornerShape(12.dp)),
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                @Suppress("UNUSED_VARIABLE")
                val observedRev = previewRevision
                previewRenderer.drawFrame(
                    canvas = drawContext.canvas.nativeCanvas,
                    widthPx = size.width.toInt(),
                    heightPx = size.height.toInt(),
                    positionMs = 1_150L,
                    beatGlow = 0.45f,
                )
            }
            val activePackName = activeStyle.customMotionPackPath?.let { path ->
                loaded.customMotionPacks.firstOrNull { it.packJsonPath == path }?.displayName
            }
            Text(
                text = activePackName ?: formatCaptionTemplateTitle(activeStyle.templateId),
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF94A3B8),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }

        // Visual Template Cards
        LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items = CaptionTemplateId.entries, key = { it.name }) { templateId ->
                CaptionStylePreviewCard(
                    templateId = templateId,
                    selected = activeStyle.customMotionPackPath == null && activeStyle.templateId == templateId,
                    onClick = {
                        if (activeStyle.customMotionPackPath != null) {
                            onEvent(EditorEvent.UpdateCaptionStyle(activeStyle.copy(templateId = templateId, customMotionPackPath = null)))
                        } else {
                            onEvent(EditorEvent.SelectCaptionTemplate(templateId))
                        }
                    },
                )
            }
        }

        // Pacing Mode (Melodic / Speech / Fast)
        val resolvedPacingId = LyricsPresetRegistry.resolvePreset(activeStyle).id
        Text("Animation Pacing", style = MaterialTheme.typography.labelMedium)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val pacingModes = listOf(
                LyricsPresetRegistry.MUSIC_SLOW_ID to "Melodic",
                LyricsPresetRegistry.SPEECH_ID to "Speech",
                LyricsPresetRegistry.MUSIC_FAST_ID to "Fast",
            )
            for ((presetId, label) in pacingModes) {
                FilterChip(
                    selected = resolvedPacingId == presetId,
                    onClick = {
                        onEvent(EditorEvent.UpdateCaptionStyle(activeStyle.copy(pacingPresetId = presetId)))
                    },
                    label = { Text(text = label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                )
            }
        }

        // Custom Motion Lyric Packs (.zip / .json via SAF — always available regardless of active template)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Custom Motion Packs", style = MaterialTheme.typography.labelMedium)
            OutlinedButton(
                onClick = { onEvent(EditorEvent.RequestImportMotionPack) },
                modifier = Modifier.heightIn(min = 40.dp),
            ) {
                Text("Import .zip / .json")
            }
        }
        if (loaded.customMotionPacks.isNotEmpty()) {
            LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(items = loaded.customMotionPacks, key = { it.packJsonPath }) { pack ->
                    FilterChip(
                        selected = activeStyle.customMotionPackPath == pack.packJsonPath,
                        onClick = {
                            onEvent(EditorEvent.UpdateCaptionStyle(activeStyle.copy(customMotionPackPath = pack.packJsonPath)))
                        },
                        label = { Text(pack.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingIcon = {
                            IconButton(
                                onClick = { onEvent(EditorEvent.DeleteMotionPack(pack.packJsonPath)) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Delete ${pack.displayName}",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }

        if (!activeStyle.customMotionPackPath.isNullOrBlank()) {
            MotionPackCustomizationSection(
                activeStyle = activeStyle,
                onUpdateStyle = { updated -> onEvent(EditorEvent.UpdateCaptionStyle(updated)) },
            )
        }

        // Size & Position Controls (unlocked for ALL 48 caption templates + custom motion packs)
        LabeledSlider(
            label = "Caption Size",
            valueText = "${(localFontScale * 100f).roundToInt()}%",
            value = localFontScale,
            range = 0.6f..1.8f,
            onValueChange = { localFontScale = it },
            onValueChangeFinished = {
                onEvent(EditorEvent.UpdateCaptionStyle(activeStyle.copy(fontSizeScale = localFontScale)))
            },
        )
        LabeledSlider(
            label = "Vertical Position",
            valueText = "${(localYFraction * 100f).roundToInt()}%",
            value = localYFraction,
            range = 0.15f..0.92f,
            onValueChange = { localYFraction = it },
            onValueChangeFinished = {
                onEvent(EditorEvent.UpdateCaptionStyle(activeStyle.copy(yFraction = localYFraction)))
            },
        )
        LabeledSlider(
            label = "Horizontal Position",
            valueText = "${(localXFraction * 100f).roundToInt()}%",
            value = localXFraction,
            range = 0.15f..0.85f,
            onValueChange = { localXFraction = it },
            onValueChangeFinished = {
                onEvent(EditorEvent.UpdateCaptionStyle(activeStyle.copy(xFraction = localXFraction)))
            },
        )
        var localRotationDeg by remember(activeStyle.rotationDegrees) {
            mutableFloatStateOf(RotationSliderMath.normalizeCaptionDegrees(activeStyle.rotationDegrees))
        }
        PrecisionSliderRow(
            label = "Rotation",
            value = localRotationDeg,
            defaultValue = 0f,
            range = -180f..180f,
            valueText = "${localRotationDeg.roundToInt()}°",
            displayMultiplier = 1f,
            valueUnitSuffix = "°",
            onValueChange = { localRotationDeg = it },
            onValueChangeFinished = {
                onEvent(
                    EditorEvent.UpdateCaptionStyle(
                        activeStyle.copy(
                            rotationDegrees = RotationSliderMath.normalizeCaptionDegrees(localRotationDeg),
                        ),
                    ),
                )
            },
        )
        val defaultPresetForReset = if (activeStyle.customMotionPackPath != null) {
            CaptionStyle(fontSizeScale = 1.0f, xFraction = 0.5f, yFraction = 0.50f)
        } else {
            CaptionPresets.defaultStyleFor(activeStyle.templateId)
        }
        val hasCustomTransform = kotlin.math.abs(localFontScale - defaultPresetForReset.fontSizeScale) > 0.01f ||
            kotlin.math.abs(localXFraction - 0.5f) > 0.01f ||
            kotlin.math.abs(localYFraction - defaultPresetForReset.yFraction) > 0.01f ||
            kotlin.math.abs(localRotationDeg) > 0.5f
        if (hasCustomTransform) {
            OutlinedButton(
                onClick = {
                    localFontScale = defaultPresetForReset.fontSizeScale
                    localXFraction = 0.5f
                    localYFraction = defaultPresetForReset.yFraction
                    localRotationDeg = 0f
                    onEvent(
                        EditorEvent.UpdateCaptionStyle(
                            activeStyle.copy(
                                fontSizeScale = defaultPresetForReset.fontSizeScale,
                                xFraction = 0.5f,
                                yFraction = defaultPresetForReset.yFraction,
                                rotationDegrees = 0f,
                            ),
                        ),
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Reset Size & Position")
            }
        }

        // Typography & Case Controls (art-directed cinematic templates keep their own font/case styling)
        val isArtDirectedTemplate = activeStyle.customMotionPackPath == null && isArtDirectedCaptionTemplate(activeStyle.templateId)
        if (isArtDirectedTemplate) {
            Text(
                text = "Art-directed layout — resize & reposition freely; font and case are styled by the template.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            // Custom Font Picker (.ttf / .otf via SAF)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Caption Font", style = MaterialTheme.typography.labelMedium)
                OutlinedButton(
                    onClick = { onEvent(EditorEvent.RequestImportCustomFont) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Import .ttf / .otf")
                }
            }
            LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "font_default") {
                    FilterChip(
                        selected = activeStyle.customFontPath == null,
                        onClick = {
                            onEvent(EditorEvent.UpdateCaptionStyle(activeStyle.copy(customFontPath = null)))
                        },
                        label = { Text("Default", maxLines = 1) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
                itemsIndexed(items = loaded.customFontPaths, key = { _, path -> path }) { idx, fontPath ->
                    val fontFile = File(fontPath)
                    val fontIndex = idx + 1
                    val rawName = fontFile.nameWithoutExtension
                    val label = if (rawName.startsWith("custom_")) {
                        "Font $fontIndex (${fontFile.extension.uppercase(Locale.US)})"
                    } else {
                        rawName.take(16)
                    }
                    FilterChip(
                        selected = activeStyle.customFontPath == fontPath,
                        onClick = {
                            onEvent(EditorEvent.UpdateCaptionStyle(activeStyle.copy(customFontPath = fontPath)))
                        },
                        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingIcon = {
                            IconButton(
                                onClick = { onEvent(EditorEvent.DeleteCustomFont(fontPath)) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Delete $label",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Uppercase", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = activeStyle.uppercase,
                    onCheckedChange = { checked ->
                        onEvent(EditorEvent.UpdateCaptionStyle(activeStyle.copy(uppercase = checked)))
                    },
                )
            }
        }

        if (doc != null && doc.lines.isNotEmpty()) {
            LabeledSlider(
                label = "Sync Offset",
                valueText = "${localOffsetMs.roundToInt()} ms",
                value = localOffsetMs,
                range = -1_500f..1_500f,
                onValueChange = { localOffsetMs = it },
                onValueChangeFinished = {
                    onEvent(EditorEvent.UpdateCaptionOffsetUs(localOffsetMs.roundToLong() * 1_000L))
                },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val next = (localOffsetMs - 50f).coerceIn(-1_500f, 1_500f)
                        localOffsetMs = next
                        onEvent(EditorEvent.UpdateCaptionOffsetUs(next.roundToLong() * 1_000L))
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("-50ms", style = MediaProTimecodeStyle, maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        localOffsetMs = 0f
                        onEvent(EditorEvent.UpdateCaptionOffsetUs(0L))
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("0ms", style = MediaProTimecodeStyle, maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        val next = (localOffsetMs + 50f).coerceIn(-1_500f, 1_500f)
                        localOffsetMs = next
                        onEvent(EditorEvent.UpdateCaptionOffsetUs(next.roundToLong() * 1_000L))
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("+50ms", style = MediaProTimecodeStyle, maxLines = 1)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${doc.lines.size} caption line(s) • tap a line to seek",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { onEvent(EditorEvent.ClearCaptions) }) {
                    Text("Clear", color = MaterialTheme.colorScheme.error)
                }
            }

            // Full scrollable timestamped transcript (0.0s, etc.)
            // Lazy + keyed: a 300-line song must not compose 300 surfaces at once on a 4 GB device.
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.heightIn(max = 420.dp),
            ) {
                // CaptionLine has no id field; startTimeUs is the natural stable key (lines are
                // sorted, unique per start, and this list is static while displayed).
                itemsIndexed(items = doc.lines, key = { index, line -> "${index}_${line.startTimeUs}" }) { _, line ->
                    val startMs = ((line.startTimeUs + doc.globalOffsetUs) / 1_000L).coerceAtLeast(0L)
                    Surface(
                        color = Color(0xFF111827),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onEvent(EditorEvent.SeekTimeline(startMs, isScrubbing = false))
                            },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                color = Color(0xFF1E293B),
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    text = formatCaptionSeconds(startMs),
                                    style = MediaProTimecodeStyle,
                                    color = Color(0xFF38BDF8),
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                )
                            }
                            Text(
                                text = line.text,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFF8FAFC),
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (line.words.isNotEmpty()) {
                                IconButton(
                                    onClick = { editingLine = line },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Edit,
                                        contentDescription = "Edit caption words",
                                        tint = Color(0xFF94A3B8),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val lineToEdit = editingLine
    if (lineToEdit != null) {
        EditCaptionLineWordsDialog(
            line = lineToEdit,
            onSaveWord = { wordId, newText ->
                onEvent(EditorEvent.UpdateCaptionWordText(wordId, newText))
                editingLine = null
            },
            onDismiss = { editingLine = null },
        )
    }
}

@Composable
private fun CaptionStylePreviewCard(
    templateId: CaptionTemplateId,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val preset = remember(templateId) {
        CaptionPresets.styleForId(templateId.name) ?: CaptionStyle(templateId = templateId)
    }
    val primary = Color(preset.primaryColorArgb.toInt())
    val accent = Color(preset.accentColorArgb.toInt())
    Column(
        modifier = Modifier
            .width(124.dp)
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0xFF1E293B) else Color(0xFF111827))
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) accent else Color(0xFF334155),
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = if (preset.uppercase) "AA" else "Aa",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = primary,
            )
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(accent),
            )
        }
        Text(
            text = formatCaptionTemplateTitle(templateId),
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) Color.White else Color(0xFFCBD5E1),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private enum class MotionPackColorRole(val label: String) {
    ACTIVE("Active"),
    SPOKEN("Spoken"),
    UPCOMING("Upcoming"),
    ACCENT("Accent"),
    SECONDARY_ACCENT("2nd Accent"),
    OUTLINE("Outline"),
    SHADOW("Shadow"),
}

private val MOTION_PACK_COLOR_SWATCHES: List<Pair<String, Long>> = listOf(
    "White" to 0xFFFFFFFFL,
    "Cream" to 0xFFFFF6E5L,
    "Cyan" to 0xFF38BDF8L,
    "Amber" to 0xFFFFB443L,
    "Crimson" to 0xFFE84838L,
    "Rose" to 0xFFFF3D8BL,
    "Mint" to 0xFF34D399L,
    "Violet" to 0xFFA78BFAL,
    "Gold" to 0xFFFACC15L,
    "Slate" to 0xFF9FB3C8L,
    "Charcoal" to 0xFF1E293BL,
    "Black" to 0xFF050A14L,
)

@Composable
private fun MotionPackCustomizationSection(
    activeStyle: CaptionStyle,
    onUpdateStyle: (CaptionStyle) -> Unit,
) {
    var selectedRoleName by rememberSaveable { mutableStateOf(MotionPackColorRole.ACTIVE.name) }
    val selectedRole = MotionPackColorRole.entries.firstOrNull { it.name == selectedRoleName }
        ?: MotionPackColorRole.ACTIVE
    val overrides = activeStyle.motionPackColors

    val selectedRoleColor: Long? = when (selectedRole) {
        MotionPackColorRole.ACTIVE -> overrides?.activeColorArgb
        MotionPackColorRole.SPOKEN -> overrides?.spokenColorArgb
        MotionPackColorRole.UPCOMING -> overrides?.upcomingColorArgb
        MotionPackColorRole.ACCENT -> overrides?.accentColorArgb
        MotionPackColorRole.SECONDARY_ACCENT -> overrides?.secondaryAccentColorArgb
        MotionPackColorRole.OUTLINE -> overrides?.strokeColorArgb
        MotionPackColorRole.SHADOW -> overrides?.shadowColorArgb
    }

    fun applyRoleColor(argb: Long?) {
        val base = overrides ?: MotionPackColorOverrides()
        val updated = when (selectedRole) {
            MotionPackColorRole.ACTIVE -> base.copy(activeColorArgb = argb)
            MotionPackColorRole.SPOKEN -> base.copy(spokenColorArgb = argb)
            MotionPackColorRole.UPCOMING -> base.copy(upcomingColorArgb = argb)
            MotionPackColorRole.ACCENT -> base.copy(accentColorArgb = argb)
            MotionPackColorRole.SECONDARY_ACCENT -> base.copy(secondaryAccentColorArgb = argb)
            MotionPackColorRole.OUTLINE -> base.copy(strokeColorArgb = argb)
            MotionPackColorRole.SHADOW -> base.copy(shadowColorArgb = argb)
        }
        onUpdateStyle(
            activeStyle.copy(
                motionPackColors = updated.takeIf { it.hasAnyOverride },
            ),
        )
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Pack Colors", style = MaterialTheme.typography.labelMedium)
                if (overrides?.hasAnyOverride == true) {
                    TextButton(
                        onClick = { onUpdateStyle(activeStyle.copy(motionPackColors = null)) },
                        modifier = Modifier.heightIn(min = 40.dp),
                    ) {
                        Text("Reset")
                    }
                }
            }

            LazyRow(
                modifier = Modifier.fillMaxWidth().horizontalEdgeFade(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(items = MotionPackColorRole.entries, key = { it.name }) { role ->
                    val roleOverride = when (role) {
                        MotionPackColorRole.ACTIVE -> overrides?.activeColorArgb
                        MotionPackColorRole.ACCENT -> overrides?.accentColorArgb
                        MotionPackColorRole.UPCOMING -> overrides?.upcomingColorArgb
                        MotionPackColorRole.SPOKEN -> overrides?.spokenColorArgb
                        MotionPackColorRole.SECONDARY_ACCENT -> overrides?.secondaryAccentColorArgb
                        MotionPackColorRole.OUTLINE -> overrides?.strokeColorArgb
                        MotionPackColorRole.SHADOW -> overrides?.shadowColorArgb
                    }
                    FilterChip(
                        selected = selectedRole == role,
                        onClick = { selectedRoleName = role.name },
                        label = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (roleOverride != null) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(Color(roleOverride.toInt()))
                                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                                    )
                                }
                                Text(
                                    text = role.label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }

            LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "pack_color_default") {
                    FilterChip(
                        selected = selectedRoleColor == null,
                        onClick = { applyRoleColor(null) },
                        label = { Text("Pack Default", maxLines = 1) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
                items(items = MOTION_PACK_COLOR_SWATCHES, key = { it.first }) { (label, argb) ->
                    val isSelected = selectedRoleColor == argb
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .widthIn(min = 48.dp)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .semantics {
                                contentDescription = "${selectedRole.label} color $label"
                            }
                            .clickable { applyRoleColor(argb) }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Color(argb.toInt()))
                                .border(
                                    width = if (isSelected) 3.dp else 1.dp,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.outline
                                    },
                                    shape = CircleShape,
                                ),
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }

            Text("3-Phase Motion (In / Loop / Out)", style = MaterialTheme.typography.labelMedium)
            LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "phase_pack_default") {
                    FilterChip(
                        selected = activeStyle.motionPackPhasePresetId == null,
                        onClick = {
                            onUpdateStyle(activeStyle.copy(motionPackPhasePresetId = null))
                        },
                        label = { Text("Pack Default", maxLines = 1) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
                items(items = MotionLyricPhasePresets.all, key = { it.id }) { preset ->
                    FilterChip(
                        selected = activeStyle.motionPackPhasePresetId == preset.id,
                        onClick = {
                            onUpdateStyle(activeStyle.copy(motionPackPhasePresetId = preset.id))
                        },
                        label = { Text(preset.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }

            val resolvedPreset = MotionLyricPhasePresets.resolve(activeStyle.motionPackPhasePresetId)
            Text(
                text = resolvedPreset?.summary ?: "Using pack motion.json In / Loop / Out choreography",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EditCaptionLineWordsDialog(
    line: CaptionLine,
    onSaveWord: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedWord by remember(line) { mutableStateOf(line.words.firstOrNull()) }
    var draftText by remember(selectedWord?.id) { mutableStateOf(selectedWord?.text.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Caption Word") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(items = line.words, key = { it.id }) { word ->
                        FilterChip(
                            selected = selectedWord?.id == word.id,
                            onClick = { selectedWord = word },
                            label = { Text(word.text) },
                        )
                    }
                }
                OutlinedTextField(
                    value = draftText,
                    onValueChange = { draftText = it },
                    label = { Text("Word text") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val word = selectedWord ?: return@Button
                    val cleaned = draftText.trim()
                    if (cleaned.isNotEmpty()) onSaveWord(word.id, cleaned)
                },
                enabled = selectedWord != null && draftText.isNotBlank(),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

private fun buildSampleCaptionPreviewDoc(style: CaptionStyle): CaptionDocument {
    if (style.templateId == CaptionTemplateId.SING_SCROLL) {
        val prevWords = listOf(
            CaptionWord("s0", "Late", 0L, 250_000L),
            CaptionWord("s1", "night", 250_000L, 500_000L),
            CaptionWord("s2", "drive", 500_000L, 750_000L),
        )
        val activeWords = listOf(
            CaptionWord("s3", "Feel", 800_000L, 1_100_000L),
            CaptionWord("s4", "the", 1_100_000L, 1_350_000L),
            CaptionWord("s5", "rhythm", 1_350_000L, 1_900_000L),
            CaptionWord("s6", "tonight", 1_900_000L, 2_500_000L),
        )
        val nextWords = listOf(
            CaptionWord("s7", "City", 2_600_000L, 3_000_000L),
            CaptionWord("s8", "lights", 3_000_000L, 3_500_000L),
            CaptionWord("s9", "fade", 3_500_000L, 4_000_000L),
        )
        val lines = listOf(
            CaptionLine("Late night drive", 0L, 750_000L, prevWords),
            CaptionLine("Feel the rhythm tonight", 800_000L, 2_500_000L, activeWords),
            CaptionLine("City lights fade", 2_600_000L, 4_000_000L, nextWords),
        )
        return CaptionDocument(
            projectId = "preview",
            rawWords = prevWords + activeWords + nextWords,
            lines = lines,
            style = style.copy(xFraction = 0.5f, yFraction = 0.36f),
        )
    }
    val words = listOf(
        CaptionWord("p1", "Feel", 0L, 600_000L),
        CaptionWord("p2", "the", 600_000L, 950_000L),
        CaptionWord("p3", "rhythm", 950_000L, 1_800_000L),
        CaptionWord("p4", "tonight", 1_800_000L, 2_800_000L),
    )
    val line = CaptionLine(
        text = "Feel the rhythm tonight",
        startTimeUs = 0L,
        endTimeUs = 2_800_000L,
        words = words,
    )
    return CaptionDocument(
        projectId = "preview",
        rawWords = words,
        lines = listOf(line),
        style = style.copy(xFraction = 0.5f, yFraction = 0.56f),
    )
}

private fun formatCaptionSeconds(ms: Long): String =
    String.format(Locale.US, "%.1fs", ms.coerceAtLeast(0L) / 1_000.0)

private fun formatCaptionTemplateTitle(id: CaptionTemplateId): String =
    id.name.split('_').joinToString(" ") { part ->
        if (part.equals("3D", ignoreCase = true)) {
            "3D"
        } else {
            part.lowercase(Locale.US).replaceFirstChar { it.uppercaseChar() }
        }
    }


private fun isArtDirectedCaptionTemplate(id: CaptionTemplateId): Boolean = when (id) {
    CaptionTemplateId.CODE_IDE_SPOTLIGHT,
    CaptionTemplateId.CODE_IDE_MULTIPLAYER,
    CaptionTemplateId.CODE_IDE_MACRO,
    CaptionTemplateId.CODE_IDE_BRIDGE,
    CaptionTemplateId.CRIMSON_CUTOUT,
    CaptionTemplateId.EDITORIAL_COLLAGE,
    CaptionTemplateId.GRUNGE_FLASH,
    CaptionTemplateId.MISTY_WORD_STACK,
    CaptionTemplateId.RGB_MONITOR,
    CaptionTemplateId.MATTE_WINDOW,
    CaptionTemplateId.CRIMSON_DOME_RAIN,
    CaptionTemplateId.THERMAL_RECEIPT,
    CaptionTemplateId.SPLIT_FLAP_BOARD,
    CaptionTemplateId.RISOGRAPH_OVERPRINT,
    CaptionTemplateId.DRAFTING_BLUEPRINT,
    CaptionTemplateId.CASSETTE_JCARD,
    CaptionTemplateId.TRANSIT_LED_STRIP,
    CaptionTemplateId.VINYL_TURNTABLE_3D,
    CaptionTemplateId.CHROME_MONOLITH_3D,
    CaptionTemplateId.CLOCKWORK_GEAR_3D,
    CaptionTemplateId.ANALOG_TAPE,
    CaptionTemplateId.SHUTTER_DRAG_SERIF -> true
    else -> false
}
