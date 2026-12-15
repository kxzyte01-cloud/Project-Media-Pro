package com.projectmediapro.app.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectmediapro.core.designsystem.theme.MediaProTimecodeStyle
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipCrop
import com.projectmediapro.core.model.OverlayKeyframe
import com.projectmediapro.core.model.SpeedRampPreset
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
import kotlinx.coroutines.flow.StateFlow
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
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                        if (parsedMs in minMs..maxMs) {
                            durationMs = parsedMs
                            if (parsedMs > sliderMaxMs) sliderMaxMs = parsedMs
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
internal fun SplitSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val minDur = TimelineSanitizer.MIN_CLIP_DURATION_MS
    val sourceSpanMs = TimelineSanitizer.effectiveSourceSpanMs(clip)
    val canSplit = !clip.isStillImage && sourceSpanMs >= minDur * 2L
    val maxSplit = (sourceSpanMs - minDur).coerceAtLeast(minDur + 1L)
    var offsetMs by remember(clip.id) { mutableLongStateOf((sourceSpanMs / 2L).coerceIn(minDur, maxSplit)) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(title = "Split Clip", onDismiss = onDismiss)
        LabeledSlider(
            label = "Split Point",
            valueText = TimeFormat.precise(offsetMs),
            value = offsetMs.toFloat(),
            range = minDur.toFloat()..maxSplit.toFloat(),
            onValueChange = { offsetMs = it.toLong().coerceIn(minDur, maxSplit) },
        )
        Button(
            onClick = { onEvent(EditorEvent.ApplySplit(offsetMs)) },
            enabled = canSplit,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Split Here")
        }
    }
}

@Composable
internal fun SpeedSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    var speed by remember(clip.id) { mutableFloatStateOf(TimelineSanitizer.effectiveSpeed(clip)) }
    var ramp by remember(clip.id) { mutableStateOf(clip.speedRamp) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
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
        Text("Speed Ramp Preset", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = SpeedRampPreset.entries, key = { it.name }) { preset ->
                FilterChip(
                    selected = ramp == preset,
                    onClick = { ramp = preset },
                    label = { Text(preset.name.replace('_', ' ')) },
                )
            }
        }
        Button(
            onClick = { onEvent(EditorEvent.ApplySpeed(speed, ramp)) },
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
        LabeledSlider("Left", "${(left * 100).roundToInt()}%", left, 0f..0.45f) { left = it }
        LabeledSlider("Right", "${(right * 100).roundToInt()}%", right, 0.55f..1f) { right = it }
        LabeledSlider("Top", "${(top * 100).roundToInt()}%", top, 0f..0.45f) { top = it }
        LabeledSlider("Bottom", "${(bottom * 100).roundToInt()}%", bottom, 0.55f..1f) { bottom = it }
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
    var cx by remember(clip.id) { mutableFloatStateOf(clip.overlayCenterX) }
    var cy by remember(clip.id) { mutableFloatStateOf(clip.overlayCenterY) }
    var wf by remember(clip.id) { mutableFloatStateOf(clip.overlayWidthFraction) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SheetHeaderRow(title = "Overlay Position & Size", onDismiss = onDismiss)
        LabeledSlider("Horizontal X", "${(cx * 100).roundToInt()}%", cx, 0.05f..0.95f) { cx = it }
        LabeledSlider("Vertical Y", "${(cy * 100).roundToInt()}%", cy, 0.05f..0.95f) { cy = it }
        LabeledSlider("Width", "${(wf * 100).roundToInt()}%", wf, 0.15f..1.0f) { wf = it }
        Button(
            onClick = { onEvent(EditorEvent.ApplyOverlayPosition(cx, cy, wf, clip.overlayStyle)) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Apply Position")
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
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val initStyle = existing?.textStyle ?: TextOverlayStyle()
    var text by remember(existing?.id) { mutableStateOf(existing?.textContent.orEmpty()) }
    var fontSize by remember(existing?.id) { mutableFloatStateOf(initStyle.fontSizeSp) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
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
        Button(
            onClick = {
                onEvent(EditorEvent.ApplyText(text.trim(), initStyle.copy(textSizeFraction = (fontSize / 360f).coerceIn(TextOverlayStyle.MIN_TEXT_SIZE_FRACTION, TextOverlayStyle.MAX_TEXT_SIZE_FRACTION))))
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
    var cx by remember(clip.id) { mutableFloatStateOf(clip.overlayCenterX) }
    var cy by remember(clip.id) { mutableFloatStateOf(clip.overlayCenterY) }
    var wf by remember(clip.id) { mutableFloatStateOf(clip.overlayWidthFraction) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SheetHeaderRow(title = "Text Position", onDismiss = onDismiss)
        LabeledSlider("Horizontal X", "${(cx * 100).roundToInt()}%", cx, 0.05f..0.95f) { cx = it }
        LabeledSlider("Vertical Y", "${(cy * 100).roundToInt()}%", cy, 0.05f..0.95f) { cy = it }
        LabeledSlider("Width", "${(wf * 100).roundToInt()}%", wf, 0.2f..1.0f) { wf = it }
        Button(
            onClick = { onEvent(EditorEvent.ApplyTextPosition(cx, cy, wf)) },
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
    val durF = clipDurMs.toFloat()
    val normalizedExisting = remember(existing, clipDurMs) {
        existing.map { kf ->
            val resolvedOffsetMs = if (kf.timeOffsetMs == 0L && kf.timeFraction > 0f) {
                (kf.timeFraction * durF).roundToLong().coerceIn(0L, clipDurMs)
            } else {
                kf.timeOffsetMs.coerceIn(0L, clipDurMs)
            }
            val resolvedFraction = if (kf.timeOffsetMs > 0L && kf.timeFraction == 0f) {
                (kf.timeOffsetMs.toFloat() / durF).coerceIn(0f, 1f)
            } else {
                kf.timeFraction.coerceIn(0f, 1f)
            }
            kf.copy(timeFraction = resolvedFraction, timeOffsetMs = resolvedOffsetMs)
        }
    }
    val localOffsetMs = (playheadMs - clip.startTimeMs.coerceAtLeast(0L)).coerceIn(0L, clipDurMs)
    val canAddOrUpdate = normalizedExisting.size < OverlayKeyframe.MAX_KEYFRAMES_PER_CLIP ||
        normalizedExisting.any { it.timeOffsetMs == localOffsetMs }
    var scale by remember(clip.id) { mutableFloatStateOf(1f) }
    var opacity by remember(clip.id) { mutableFloatStateOf(1f) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(
            title = "Keyframes (${existing.size}/${OverlayKeyframe.MAX_KEYFRAMES_PER_CLIP})",
            onDismiss = onDismiss,
        )
        Text(
            text = "Keyframing at local offset ${TimeFormat.precise(localOffsetMs)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LabeledSlider(
            label = "Scale",
            valueText = String.format(Locale.US, "%.2fx", scale),
            value = scale,
            range = OverlayKeyframe.MIN_SCALE..OverlayKeyframe.MAX_SCALE,
        ) { scale = it }
        LabeledSlider("Opacity", "${(opacity * 100).roundToInt()}%", opacity, 0f..1f) { opacity = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { onEvent(EditorEvent.ApplyKeyframes(emptyList())) },
                enabled = existing.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) {
                Text("Clear All")
            }
            Button(
                onClick = {
                    val fraction = (localOffsetMs.toFloat() / durF).coerceIn(0f, 1f)
                    val next = (normalizedExisting.filterNot { it.timeOffsetMs == localOffsetMs } +
                        OverlayKeyframe(
                            timeFraction = fraction,
                            timeOffsetMs = localOffsetMs,
                            centerX = clip.overlayCenterX,
                            centerY = clip.overlayCenterY,
                            scale = scale,
                            opacity = opacity,
                        )).sortedBy { it.timeFraction }
                    onEvent(EditorEvent.ApplyKeyframes(next))
                },
                enabled = canAddOrUpdate,
                modifier = Modifier.weight(1f),
            ) {
                Text("Add Keyframe")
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
    var localYFraction by remember(activeStyle.yFraction) { mutableFloatStateOf(activeStyle.yFraction) }
    var editingLine by remember { mutableStateOf<CaptionLine?>(null) }

    val previewRenderer = remember { CaptionCanvasRenderer() }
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
                label = { Text("Captions (Speech)", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            )
            FilterChip(
                selected = selectedMode != LyricsPipelineMode.CAPTIONS_SPEECH,
                onClick = { selectedModeName = LyricsPipelineMode.LYRICS_AUTO.name },
                label = { Text("Lyrics (Music)", maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                        "Captions Mode uses offline Open Whisper (download in Settings). You can also paste a script above or tap Import LRC / SRT."
                    } else {
                        "Lyrics Mode uses offline sherpa-onnx models. For English songs, download Parakeet EN (highest accuracy) or Zipformer EN in Settings → Offline Lyrics AI Models, or paste lyrics above (Omnilingual 1600+ has no language lock and can drift on loud instrumentals)."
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
            Text(
                text = formatCaptionTemplateTitle(activeStyle.templateId),
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF94A3B8),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }

        // Visual Template Cards
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items = CaptionTemplateId.entries, key = { it.name }) { templateId ->
                CaptionStylePreviewCard(
                    templateId = templateId,
                    selected = activeStyle.templateId == templateId,
                    onClick = { onEvent(EditorEvent.SelectCaptionTemplate(templateId)) },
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

        // Style Customization Controls (art-directed cinematic templates lock their own framing/case)
        val isArtDirectedTemplate = isArtDirectedCaptionTemplate(activeStyle.templateId)
        if (isArtDirectedTemplate) {
            Text(
                text = "Art-directed cinematic layout — pacing and sync offset adapt automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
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
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (line in doc.lines) {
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
            .width(102.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0xFF1E293B) else Color(0xFF111827))
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) accent else Color(0xFF334155),
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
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
            overflow = TextOverflow.Ellipsis,
        )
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
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
            style = style.copy(yFraction = 0.36f),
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
        style = style.copy(yFraction = 0.56f),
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
    CaptionTemplateId.SING_SCROLL,
    CaptionTemplateId.VINYL_TURNTABLE_3D,
    CaptionTemplateId.CHROME_MONOLITH_3D,
    CaptionTemplateId.CLOCKWORK_GEAR_3D,
    CaptionTemplateId.SPEECH_CADENCE_ESSAY,
    CaptionTemplateId.REFRACT_GLASS_LYRIC,
    CaptionTemplateId.WIRE_DESK_DISPATCH,
    CaptionTemplateId.KINETIC_REDACT_REVEAL,
    CaptionTemplateId.CHAPTER_INDEX_CARD,
    CaptionTemplateId.PULSE_WAVE_LYRIC,
    CaptionTemplateId.ANALOG_TAPE -> true
    else -> false
}
