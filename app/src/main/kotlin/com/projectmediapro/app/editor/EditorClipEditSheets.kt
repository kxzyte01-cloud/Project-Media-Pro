package com.projectmediapro.app.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipCrop
import com.projectmediapro.core.model.OverlayKeyframe
import com.projectmediapro.core.model.SpeedRampPreset
import com.projectmediapro.core.model.TextOverlayStyle
import com.projectmediapro.core.model.TimeFormat
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.feature.captions.CaptionTemplateId
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun TrimSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val realSrcDur = TimelineSanitizer.effectiveSourceDurationMs(clip)
    val canTrim = realSrcDur > 200L
    val sliderMax = realSrcDur.coerceAtLeast(201L)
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
            startMs = it.toLong().coerceAtMost((endMs - 200L).coerceAtLeast(0L))
        }
        LabeledSlider("End", TimeFormat.precise(endMs), endMs.toFloat(), 0f..sliderMax.toFloat()) {
            endMs = it.toLong().coerceAtLeast(startMs + 200L).coerceAtMost(sliderMax)
        }
        Button(
            onClick = { onEvent(EditorEvent.ApplyTrim(startMs, endMs)) },
            enabled = canTrim,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Apply Trim")
        }
    }
}

@Composable
internal fun SplitSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val realDurMs = TimelineSanitizer.effectiveDurationMs(clip)
    val canSplit = realDurMs > 200L
    val maxSplit = (realDurMs - 100L).coerceAtLeast(101L)
    var offsetMs by remember(clip.id) { mutableLongStateOf((realDurMs / 2L).coerceIn(100L, maxSplit)) }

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
            range = 100f..maxSplit.toFloat(),
            onValueChange = { offsetMs = it.toLong() },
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
    var startMs by remember(clip.id) { mutableLongStateOf(clip.startTimeMs.coerceAtLeast(0L)) }
    var durMs by remember(clip.id) { mutableLongStateOf(TimelineSanitizer.effectiveDurationMs(clip)) }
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
        LabeledSlider("Duration", TimeFormat.standard(durMs), durMs.toFloat(), 300f..maxDur.toFloat()) {
            durMs = it.toLong()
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
    var startMs by remember(clip.id) { mutableLongStateOf(clip.startTimeMs.coerceAtLeast(0L)) }
    var durMs by remember(clip.id) { mutableLongStateOf(TimelineSanitizer.effectiveDurationMs(clip)) }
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
        LabeledSlider("Duration", TimeFormat.standard(durMs), durMs.toFloat(), 300f..maxDur.toFloat()) {
            durMs = it.toLong()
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
    val localOffsetMs = (playheadMs - clip.startTimeMs.coerceAtLeast(0L)).coerceAtLeast(0L)
    var scale by remember(clip.id) { mutableFloatStateOf(1f) }
    var opacity by remember(clip.id) { mutableFloatStateOf(1f) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(title = "Keyframes (${existing.size})", onDismiss = onDismiss)
        Text(
            text = "Keyframing at local offset ${TimeFormat.precise(localOffsetMs)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LabeledSlider("Scale", String.format(Locale.US, "%.2fx", scale), scale, 0.25f..3.0f) { scale = it }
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
                    val next = (existing.filterNot { it.timeOffsetMs == localOffsetMs } +
                        OverlayKeyframe(
                            timeOffsetMs = localOffsetMs,
                            centerX = clip.overlayCenterX,
                            centerY = clip.overlayCenterY,
                            scale = scale,
                            opacity = opacity,
                        )).sortedBy { it.timeOffsetMs }
                    onEvent(EditorEvent.ApplyKeyframes(next))
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Add Keyframe")
            }
        }
    }
}

/**
 * Offline Captions & Kinetic Lyric Templates sheet:
 * - Wires Generate Captions, Import SRT, Clear Captions, all [CaptionTemplateId] templates,
 *   and debounced Sync Offset (`globalOffsetUs` committed on `onValueChangeFinished`).
 * - Renders synced lines inside the single sheet scroll container (zero nested LazyColumn conflict).
 */
@Composable
internal fun CaptionsSheet(
    loaded: EditorUiState.Loaded,
    onEvent: (EditorEvent) -> Unit,
    onImportSrt: () -> Unit,
    onDismiss: () -> Unit,
) {
    val doc = loaded.captionDocument
    var scriptInput by remember { mutableStateOf("") }
    val committedOffsetMs = ((doc?.globalOffsetUs ?: 0L) / 1_000L).toFloat()
    var localOffsetMs by remember(doc?.globalOffsetUs) { mutableFloatStateOf(committedOffsetMs) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderRow(title = "Offline Captions & Lyrics", onDismiss = onDismiss)

        OutlinedTextField(
            value = scriptInput,
            onValueChange = { scriptInput = it },
            label = { Text("Optional lyrics / script for alignment") },
            modifier = Modifier.fillMaxWidth(),
            maxLines = 3,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    onEvent(EditorEvent.GenerateCaptions(scriptInput.takeIf { it.isNotBlank() }))
                },
                enabled = !loaded.isTranscribingCaptions,
                modifier = Modifier.weight(1f),
            ) {
                if (loaded.isTranscribingCaptions) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text("Generate")
            }
            OutlinedButton(
                onClick = onImportSrt,
                enabled = !loaded.isTranscribingCaptions,
                modifier = Modifier.weight(1f),
            ) {
                Text("Import SRT")
            }
        }

        if (doc != null) {
            Text("Lyric Template", style = MaterialTheme.typography.labelMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items = CaptionTemplateId.entries, key = { it.name }) { templateId ->
                    FilterChip(
                        selected = doc.style.templateId == templateId,
                        onClick = { onEvent(EditorEvent.SelectCaptionTemplate(templateId)) },
                        label = { Text(templateId.name.replace('_', ' ')) },
                    )
                }
            }

            LabeledSlider(
                label = "Sync Offset",
                valueText = "${localOffsetMs.roundToInt()} ms",
                value = localOffsetMs,
                range = -1_500f..1_500f,
                onValueChange = { localOffsetMs = it },
                onValueChangeFinished = {
                    onEvent(EditorEvent.UpdateCaptionOffsetUs(localOffsetMs.toLong() * 1_000L))
                },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${doc.lines.size} caption line(s) synced offline",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { onEvent(EditorEvent.ClearCaptions) }) {
                    Text("Clear", color = MaterialTheme.colorScheme.error)
                }
            }

            // Bounded non-lazy preview avoids nested scroll conflicts inside ModalBottomSheet.
            val previewLines = remember(doc.lines) { doc.lines.take(12) }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (line in previewLines) {
                    Text(
                        text = "${TimeFormat.standard(line.startTimeUs / 1_000L)}  ${line.text}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (doc.lines.size > previewLines.size) {
                    Text(
                        text = "+ ${doc.lines.size - previewLines.size} more lines",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
