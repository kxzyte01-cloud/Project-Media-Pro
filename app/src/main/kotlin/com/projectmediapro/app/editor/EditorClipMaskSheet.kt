package com.projectmediapro.app.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectmediapro.app.R
import com.projectmediapro.app.playback.effects.AutoCutoutRegistry
import com.projectmediapro.core.model.AutoCutoutConfig
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipMaskCombineMode
import com.projectmediapro.core.model.ClipMaskLayer
import com.projectmediapro.core.model.ClipMaskShape
import com.projectmediapro.core.model.ClipMaskStack
import kotlin.math.roundToInt

/**
 * Dark-studio sheet for configuring up to 3 stackable shape masks (Circle, Rounded Rect,
 * Split Wipe, Diamond, Heart) with Intersect/Union stacking, feathering, inversion, and
 * a live SDF mask preview.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ClipMaskSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
    showAutoCutout: Boolean = true,
) {
    val initialStack = remember(clip.id, clip.mask) {
        clip.mask?.sanitized() ?: ClipMaskStack()
    }
    var layers by remember(clip.id, clip.mask) { mutableStateOf(initialStack.layers) }
    var combineMode by remember(clip.id, clip.mask) { mutableStateOf(initialStack.combineMode) }
    var selectedIdx by remember(clip.id, clip.mask) { mutableIntStateOf(0) }
    val initialCutout = remember(clip.id, clip.visualEffects?.autoCutout) {
        clip.visualEffects?.autoCutout?.sanitized() ?: AutoCutoutConfig.DISABLED
    }
    var cutoutConfig by remember(clip.id, clip.visualEffects?.autoCutout) {
        mutableStateOf(initialCutout)
    }
    val cutoutModelReady by AutoCutoutRegistry.isModelAvailableFlow.collectAsStateWithLifecycle()

    val safeIndex = if (layers.isEmpty()) -1 else selectedIdx.coerceIn(0, layers.lastIndex)
    val activeLayer = if (safeIndex >= 0) layers[safeIndex] else null
    val draftStack = ClipMaskStack(layers = layers, combineMode = combineMode).sanitized()

    fun updateActiveLayer(transform: (ClipMaskLayer) -> ClipMaskLayer) {
        if (safeIndex !in layers.indices) return
        layers = layers.mapIndexed { idx, layer ->
            if (idx == safeIndex) transform(layer).sanitized() else layer
        }
    }

    val previewBitmap = remember(draftStack) {
        ClipMaskBitmapHelper.getOrCreateImageBitmap(draftStack, 320f, 180f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SheetHeaderRow(
            title = stringResource(R.string.editor_mask_title),
            onDismiss = onDismiss,
        )

        if (showAutoCutout) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                    .border(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant,
                        RoundedCornerShape(14.dp),
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = cutoutConfig.enabled,
                            role = Role.Switch,
                            onValueChange = { enabled ->
                                cutoutConfig = cutoutConfig.copy(enabled = enabled).sanitized()
                            },
                        ),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.editor_cutout_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = stringResource(
                                if (cutoutModelReady) R.string.editor_cutout_ready
                                else R.string.editor_cutout_missing,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (cutoutModelReady) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    Switch(
                        checked = cutoutConfig.enabled,
                        onCheckedChange = null,
                    )
                }
                if (cutoutConfig.enabled) {
                    LabeledSlider(
                        label = stringResource(R.string.editor_cutout_edge_feather),
                        valueText = "${(cutoutConfig.edgeFeather * 100f / AutoCutoutConfig.MAX_EDGE_FEATHER).roundToInt()}%",
                        value = cutoutConfig.edgeFeather,
                        range = 0f..AutoCutoutConfig.MAX_EDGE_FEATHER,
                        onValueChange = { f ->
                            cutoutConfig = cutoutConfig.copy(edgeFeather = f).sanitized()
                        },
                    )
                    LabeledSlider(
                        label = stringResource(R.string.editor_cutout_edge_choke),
                        valueText = "${(cutoutConfig.edgeChoke * 100f).roundToInt()}%",
                        value = cutoutConfig.edgeChoke,
                        range = AutoCutoutConfig.MIN_EDGE_CHOKE..AutoCutoutConfig.MAX_EDGE_CHOKE,
                        onValueChange = { c ->
                            cutoutConfig = cutoutConfig.copy(edgeChoke = c).sanitized()
                        },
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = cutoutConfig.inverted,
                                role = Role.Switch,
                                onValueChange = { inv ->
                                    cutoutConfig = cutoutConfig.copy(inverted = inv).sanitized()
                                },
                            ),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.editor_cutout_invert),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Switch(
                            checked = cutoutConfig.inverted,
                            onCheckedChange = null,
                        )
                    }
                }
            }
        }

        // Live mask preview stage (16:9 frame inside dark-studio container to preserve circle/shape aspect)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF090D16))
                .border(1.dp, Color(0xFF283548), RoundedCornerShape(14.dp))
                .padding(6.dp)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .height(108.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
            ) {
                drawRect(
                    brush = Brush.linearGradient(
                        listOf(Color(0xFF38BDF8), Color(0xFF818CF8), Color(0xFFF472B6)),
                    ),
                )
                val maskImg = previewBitmap
                if (maskImg != null) {
                    drawImage(
                        image = maskImg,
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1)),
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
        }

        // Stackable layer selector + Add button (up to 3 layers, wraps cleanly on compact screens)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            layers.forEachIndexed { idx, _ ->
                FilterChip(
                    selected = idx == safeIndex,
                    onClick = { selectedIdx = idx },
                    label = { Text(stringResource(R.string.editor_mask_layer_n, idx + 1), maxLines = 1) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
            if (layers.size < ClipMaskStack.MAX_MASKS_PER_CLIP) {
                OutlinedButton(
                    onClick = {
                        val next = layers + ClipMaskLayer(shape = ClipMaskShape.CIRCLE)
                        layers = next
                        selectedIdx = next.lastIndex
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.editor_mask_add_layer), maxLines = 1)
                }
            }
        }

        // Intersect / Union combine mode when 2+ masks are stacked
        if (layers.size >= 2) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = combineMode == ClipMaskCombineMode.INTERSECT,
                    onClick = { combineMode = ClipMaskCombineMode.INTERSECT },
                    label = { Text(stringResource(R.string.editor_mask_combine_intersect), maxLines = 1) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                )
                FilterChip(
                    selected = combineMode == ClipMaskCombineMode.UNION,
                    onClick = { combineMode = ClipMaskCombineMode.UNION },
                    label = { Text(stringResource(R.string.editor_mask_combine_union), maxLines = 1) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                )
            }
        }

        if (activeLayer == null) {
            Text(
                text = stringResource(R.string.editor_mask_empty_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            // Shape selector chips
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val shapes = listOf(
                    ClipMaskShape.CIRCLE,
                    ClipMaskShape.ROUNDED_RECT,
                    ClipMaskShape.LINEAR_SPLIT,
                    ClipMaskShape.DIAMOND,
                    ClipMaskShape.HEART,
                )
                for (shape in shapes) {
                    FilterChip(
                        selected = activeLayer.shape == shape,
                        onClick = { updateActiveLayer { it.copy(shape = shape) } },
                        label = { Text(maskShapeLabel(shape), maxLines = 1) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }

            LabeledSlider(
                label = stringResource(R.string.editor_mask_center_x),
                valueText = "${(activeLayer.centerX * 100f).roundToInt()}%",
                value = activeLayer.centerX,
                range = 0f..1f,
                onValueChange = { x -> updateActiveLayer { it.copy(centerX = x) } },
            )
            LabeledSlider(
                label = stringResource(R.string.editor_mask_center_y),
                valueText = "${(activeLayer.centerY * 100f).roundToInt()}%",
                value = activeLayer.centerY,
                range = 0f..1f,
                onValueChange = { y -> updateActiveLayer { it.copy(centerY = y) } },
            )
            if (activeLayer.shape != ClipMaskShape.LINEAR_SPLIT) {
                LabeledSlider(
                    label = stringResource(R.string.editor_mask_width),
                    valueText = "${(activeLayer.widthFraction * 100f).roundToInt()}%",
                    value = activeLayer.widthFraction,
                    range = ClipMaskLayer.MIN_SIZE_FRACTION..ClipMaskLayer.MAX_SIZE_FRACTION,
                    onValueChange = { w -> updateActiveLayer { it.copy(widthFraction = w) } },
                )
                LabeledSlider(
                    label = stringResource(R.string.editor_mask_height),
                    valueText = "${(activeLayer.heightFraction * 100f).roundToInt()}%",
                    value = activeLayer.heightFraction,
                    range = ClipMaskLayer.MIN_SIZE_FRACTION..ClipMaskLayer.MAX_SIZE_FRACTION,
                    onValueChange = { h -> updateActiveLayer { it.copy(heightFraction = h) } },
                )
            }
            if (activeLayer.shape == ClipMaskShape.ROUNDED_RECT) {
                LabeledSlider(
                    label = stringResource(R.string.editor_mask_corner_radius),
                    valueText = "${(activeLayer.cornerRadius * 200f).roundToInt()}%",
                    value = activeLayer.cornerRadius,
                    range = 0f..ClipMaskLayer.MAX_CORNER_RADIUS,
                    onValueChange = { r -> updateActiveLayer { it.copy(cornerRadius = r) } },
                )
            }
            LabeledSlider(
                label = stringResource(R.string.editor_mask_rotation),
                valueText = "${activeLayer.rotationDegrees.roundToInt()}°",
                value = activeLayer.rotationDegrees,
                range = -180f..180f,
                onValueChange = { deg -> updateActiveLayer { it.copy(rotationDegrees = deg) } },
            )
            LabeledSlider(
                label = stringResource(R.string.editor_mask_feather),
                valueText = "${(activeLayer.feather * 250f).roundToInt()}%",
                value = activeLayer.feather,
                range = 0f..ClipMaskLayer.MAX_FEATHER,
                onValueChange = { f -> updateActiveLayer { it.copy(feather = f) } },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = activeLayer.inverted,
                        role = Role.Switch,
                        onValueChange = { inv -> updateActiveLayer { it.copy(inverted = inv) } },
                    ),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.editor_mask_invert),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Switch(
                    checked = activeLayer.inverted,
                    onCheckedChange = null,
                )
            }

            if (layers.size > 1) {
                TextButton(
                    onClick = {
                        val next = layers.filterIndexed { idx, _ -> idx != safeIndex }
                        layers = next
                        selectedIdx = (safeIndex - 1).coerceAtLeast(0)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = stringResource(R.string.editor_mask_remove_layer),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = {
                    layers = emptyList()
                    cutoutConfig = AutoCutoutConfig.DISABLED
                    if (showAutoCutout) {
                        onEvent(EditorEvent.ApplyClipMaskAndAutoCutout(mask = null, autoCutout = null))
                    } else {
                        onEvent(EditorEvent.ApplyClipMask(null))
                    }
                    onDismiss()
                },
                enabled = layers.isNotEmpty() ||
                    clip.hasActiveMask ||
                    (showAutoCutout && (cutoutConfig.enabled || clip.visualEffects?.hasAutoCutout == true)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.editor_mask_clear), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Button(
                onClick = {
                    val nextMask = draftStack.takeUnless { it.isIdentity }
                    if (showAutoCutout) {
                        val nextCutout = cutoutConfig.sanitized().takeUnless { it.isIdentity }
                        onEvent(EditorEvent.ApplyClipMaskAndAutoCutout(mask = nextMask, autoCutout = nextCutout))
                    } else {
                        onEvent(EditorEvent.ApplyClipMask(nextMask))
                    }
                    onDismiss()
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.editor_mask_apply), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun maskShapeLabel(shape: ClipMaskShape): String = stringResource(
    when (shape) {
        ClipMaskShape.NONE -> R.string.editor_anim_none
        ClipMaskShape.CIRCLE -> R.string.editor_mask_shape_circle
        ClipMaskShape.ROUNDED_RECT -> R.string.editor_mask_shape_rect
        ClipMaskShape.LINEAR_SPLIT -> R.string.editor_mask_shape_split
        ClipMaskShape.DIAMOND -> R.string.editor_mask_shape_diamond
        ClipMaskShape.HEART -> R.string.editor_mask_shape_heart
    },
)
