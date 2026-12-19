package com.projectmediapro.app.editor

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.projectmediapro.core.designsystem.theme.MediaProTimecodeStyle
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.MorphEasing
import com.projectmediapro.core.model.MorphMotionMode
import com.projectmediapro.core.model.MorphShapeConfig
import com.projectmediapro.core.model.MorphShapePreset
import com.projectmediapro.core.model.MorphShapePresets
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Dark Studio sheet for creating and customizing Morphing Vector Shapes, badges, and stickers
 * backed by AndroidX `graphics-shapes` (`RoundedPolygon` + `Morph`).
 */
@Composable
internal fun MorphShapeSheet(
    existing: Clip?,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    val initial = remember(existing?.id) {
        (existing?.morphShape ?: MorphShapePresets.ALL.first().config).sanitized()
    }
    var startShape by remember(existing?.id) { mutableStateOf(initial.startShape) }
    var endShape by remember(existing?.id) { mutableStateOf(initial.endShape) }
    var motionMode by remember(existing?.id) { mutableStateOf(initial.motionMode) }
    var easing by remember(existing?.id) { mutableStateOf(initial.easing) }
    var staticProgress by remember(existing?.id) { mutableFloatStateOf(initial.staticProgress) }
    var cycleDurationMs by remember(existing?.id) { mutableLongStateOf(initial.cycleDurationMs) }
    var spinDegreesPerSec by remember(existing?.id) { mutableFloatStateOf(initial.spinDegreesPerSec) }
    var fillColorArgb by remember(existing?.id) { mutableLongStateOf(initial.fillColorArgb) }
    var gradientEnabled by remember(existing?.id) { mutableStateOf(initial.gradientEndColorArgb != null) }
    var gradientEndColorArgb by remember(existing?.id) {
        mutableLongStateOf(initial.gradientEndColorArgb ?: MorphShapeConfig.DEFAULT_GRADIENT_END_COLOR_ARGB)
    }
    var strokeColorArgb by remember(existing?.id) { mutableLongStateOf(initial.strokeColorArgb) }
    var strokeWidthFraction by remember(existing?.id) { mutableFloatStateOf(initial.strokeWidthFraction) }
    var labelText by remember(existing?.id) { mutableStateOf(initial.labelText) }
    var labelColorArgb by remember(existing?.id) { mutableLongStateOf(initial.labelColorArgb) }
    var shadowEnabled by remember(existing?.id) { mutableStateOf(initial.shadowEnabled) }

    val draftConfig = remember(
        startShape,
        endShape,
        motionMode,
        easing,
        staticProgress,
        cycleDurationMs,
        spinDegreesPerSec,
        fillColorArgb,
        gradientEnabled,
        gradientEndColorArgb,
        strokeColorArgb,
        strokeWidthFraction,
        labelText,
        labelColorArgb,
        shadowEnabled,
    ) {
        MorphShapeConfig(
            startShape = startShape,
            endShape = endShape,
            motionMode = motionMode,
            easing = easing,
            staticProgress = staticProgress,
            cycleDurationMs = cycleDurationMs,
            spinDegreesPerSec = spinDegreesPerSec,
            fillColorArgb = fillColorArgb,
            gradientEndColorArgb = if (gradientEnabled) gradientEndColorArgb else null,
            strokeColorArgb = strokeColorArgb,
            strokeWidthFraction = strokeWidthFraction,
            labelText = labelText,
            labelColorArgb = labelColorArgb,
            shadowEnabled = shadowEnabled,
        ).sanitized()
    }

    val previewRenderer = remember { MorphShapeCanvasRenderer() }
    var previewElapsedMs by remember { mutableLongStateOf(0L) }
    val needsLiveClock = motionMode != MorphMotionMode.STATIC || spinDegreesPerSec != 0f
    val latestMotionMode by rememberUpdatedState(motionMode)
    val latestCycleDurationMs by rememberUpdatedState(cycleDurationMs)
    LaunchedEffect(needsLiveClock) {
        if (!needsLiveClock) {
            previewElapsedMs = 0L
            return@LaunchedEffect
        }
        var startNs = 0L
        while (true) {
            withFrameNanos { frameNs ->
                if (startNs == 0L) startNs = frameNs
                val elapsed = (frameNs - startNs) / 1_000_000L
                previewElapsedMs = if (latestMotionMode == MorphMotionMode.ONCE) {
                    val loopSpan = (latestCycleDurationMs + 600L).coerceAtLeast(600L)
                    elapsed % loopSpan
                } else {
                    elapsed
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .navigationBarsPadding()
            .imePadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = if (existing == null) "Add Morphing Shape" else "Edit Morphing Shape",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )

        // Live 60fps AndroidX graphics-shapes preview matching Preview Stage & Export 1:1
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(136.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.background)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val diameter = min(size.width, size.height) * 0.74f
                drawIntoCanvas { canvas ->
                    previewRenderer.drawMorphShape(
                        canvas = canvas.nativeCanvas,
                        config = draftConfig,
                        centerX = size.width * 0.5f,
                        centerY = size.height * 0.5f,
                        diameterPx = diameter,
                        elapsedMs = previewElapsedMs,
                        durationMs = cycleDurationMs,
                    )
                }
            }
        }

        // 1-Tap Studio Presets
        Text(
            text = "Studio Presets",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(end = 8.dp),
        ) {
            items(MorphShapePresets.ALL, key = { it.id }) { preset ->
                val isMatch = draftConfig == preset.config.sanitized()
                FilterChip(
                    selected = isMatch,
                    onClick = {
                        val c = preset.config
                        startShape = c.startShape
                        endShape = c.endShape
                        motionMode = c.motionMode
                        easing = c.easing
                        staticProgress = c.staticProgress
                        cycleDurationMs = c.cycleDurationMs
                        spinDegreesPerSec = c.spinDegreesPerSec
                        fillColorArgb = c.fillColorArgb
                        gradientEnabled = c.gradientEndColorArgb != null
                        gradientEndColorArgb = c.gradientEndColorArgb ?: MorphShapeConfig.DEFAULT_GRADIENT_END_COLOR_ARGB
                        strokeColorArgb = c.strokeColorArgb
                        strokeWidthFraction = c.strokeWidthFraction
                        labelText = c.labelText
                        labelColorArgb = c.labelColorArgb
                        shadowEnabled = c.shadowEnabled
                    },
                    label = { Text(preset.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }

        // Start Shape
        Text(
            text = "Start Shape",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(end = 8.dp),
        ) {
            items(MorphShapePreset.entries, key = { "start_${it.name}" }) { preset ->
                FilterChip(
                    selected = startShape == preset,
                    onClick = { startShape = preset },
                    label = { Text(preset.displayLabel, maxLines = 1) },
                )
            }
        }

        // End Shape
        Text(
            text = "End Shape",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(end = 8.dp),
        ) {
            items(MorphShapePreset.entries, key = { "end_${it.name}" }) { preset ->
                FilterChip(
                    selected = endShape == preset,
                    onClick = { endShape = preset },
                    label = { Text(preset.displayLabel, maxLines = 1) },
                )
            }
        }

        // Motion Mode & Easing
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (mode in MorphMotionMode.entries) {
                FilterChip(
                    selected = motionMode == mode,
                    onClick = { motionMode = mode },
                    label = { Text(mode.displayLabel, maxLines = 1) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (motionMode != MorphMotionMode.STATIC) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (curve in MorphEasing.entries) {
                    FilterChip(
                        selected = easing == curve,
                        onClick = { easing = curve },
                        label = { Text(curve.displayLabel, maxLines = 1) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Morph Progress (Static) OR Cycle Speed (Ping-Pong / Once)
        if (motionMode == MorphMotionMode.STATIC) {
            MorphSliderRow(
                label = "Morph Blend",
                valueLabel = "${(staticProgress * 100f).roundToInt()}%",
                value = staticProgress,
                range = 0f..1f,
                onValueChange = { staticProgress = it },
            )
        } else {
            val minSec = MorphShapeConfig.MIN_CYCLE_DURATION_MS / 1000f
            val maxSec = MorphShapeConfig.MAX_CYCLE_DURATION_MS / 1000f
            val sec = cycleDurationMs / 1000f
            MorphSliderRow(
                label = "Morph Speed",
                valueLabel = String.format(Locale.US, "%.1fs", sec),
                value = sec.coerceIn(minSec, maxSec),
                range = minSec..maxSec,
                onValueChange = {
                    cycleDurationMs = (it * 1000f).roundToInt().toLong()
                        .coerceIn(MorphShapeConfig.MIN_CYCLE_DURATION_MS, MorphShapeConfig.MAX_CYCLE_DURATION_MS)
                },
            )
        }

        MorphSliderRow(
            label = "Spin",
            valueLabel = "${spinDegreesPerSec.roundToInt()}°/s",
            value = spinDegreesPerSec,
            range = -180f..180f,
            onValueChange = { spinDegreesPerSec = it },
        )

        MorphSliderRow(
            label = "Outline",
            valueLabel = "${(strokeWidthFraction * 100f).roundToInt()}%",
            value = strokeWidthFraction,
            range = 0f..MorphShapeConfig.MAX_STROKE_WIDTH_FRACTION,
            onValueChange = { strokeWidthFraction = it },
        )

        // Fill Color Swatches
        Text(
            text = "Fill Color",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        MorphColorSwatchRow(
            swatches = MorphShapeConfig.FILL_SWATCHES,
            selectedArgb = fillColorArgb,
            prefix = "fill",
            onSelect = { fillColorArgb = it },
        )

        // Gradient Toggle + End Swatches
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Gradient Fill",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Switch(
                checked = gradientEnabled,
                onCheckedChange = { gradientEnabled = it },
            )
        }
        if (gradientEnabled) {
            MorphColorSwatchRow(
                swatches = MorphShapeConfig.FILL_SWATCHES,
                selectedArgb = gradientEndColorArgb,
                prefix = "grad",
                onSelect = { gradientEndColorArgb = it },
            )
        }

        // Stroke Color Swatches
        if (strokeWidthFraction > 0.002f) {
            Text(
                text = "Outline Color",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MorphColorSwatchRow(
                swatches = MorphShapeConfig.STROKE_SWATCHES,
                selectedArgb = strokeColorArgb,
                prefix = "stroke",
                onSelect = { strokeColorArgb = it },
            )
        }

        // Optional Centered Badge Label
        OutlinedTextField(
            value = labelText,
            onValueChange = { labelText = it.replace('\n', ' ').take(MorphShapeConfig.MAX_LABEL_LENGTH) },
            label = { Text("Badge Label (optional)") },
            placeholder = { Text("NEW, LIVE, PRO...") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        if (labelText.isNotBlank()) {
            Text(
                text = "Label Color",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MorphColorSwatchRow(
                swatches = MorphShapeConfig.STROKE_SWATCHES,
                selectedArgb = labelColorArgb,
                prefix = "label",
                onSelect = { labelColorArgb = it },
            )
        }

        // Drop Shadow Toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Drop Shadow",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Switch(
                checked = shadowEnabled,
                onCheckedChange = { shadowEnabled = it },
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Text("Cancel")
            }
            Button(
                onClick = {
                    onEvent(EditorEvent.ApplyMorphShape(config = draftConfig, clipId = existing?.id))
                    onDismiss()
                },
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Text(if (existing == null) "Add Shape" else "Save Shape")
            }
        }
    }
}

@Composable
private fun MorphSliderRow(
    label: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = valueLabel,
                style = MediaProTimecodeStyle,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun MorphColorSwatchRow(
    swatches: List<Long>,
    selectedArgb: Long,
    prefix: String,
    onSelect: (Long) -> Unit,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(vertical = 2.dp),
    ) {
        items(swatches, key = { "${prefix}_$it" }) { argb ->
            val selected = argb == selectedArgb
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.RadioButton) { onSelect(argb) }
                    .semantics {
                        val colorLabel = morphSwatchName(argb)
                        contentDescription = if (selected) "Selected $colorLabel" else "Select $colorLabel"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(if (selected) 34.dp else 28.dp)
                        .clip(CircleShape)
                        .background(Color(argb.toInt()))
                        .border(
                            width = if (selected) 2.5.dp else 1.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            shape = CircleShape,
                        ),
                )
            }
        }
    }
}

private fun morphSwatchName(argb: Long): String = when (argb) {
    0xFF38BDF8L -> "Cyan"
    0xFF818CF8L -> "Indigo"
    0xFFF472B6L -> "Rose"
    0xFFFB7185L -> "Coral"
    0xFFFBBF24L -> "Amber"
    0xFF34D399L -> "Emerald"
    0xFFA78BFAL -> "Violet"
    0xFF111827L -> "Charcoal"
    0xFF0B0F17L -> "Obsidian"
    0xFFFFFFFFL -> "White"
    else -> String.format(Locale.US, "#%06X", argb and 0xFFFFFFL)
}
