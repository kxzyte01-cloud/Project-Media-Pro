package com.projectmediapro.app.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure presentation router deciding which [EditorDialog]s open as docked, non-modal panels
 * below the live preview (keeping playback, scrubbing, and RUN-1 direct manipulation active)
 * versus compact modal bottom sheets.
 */
object EditorDialogPresentation {

    /**
     * Returns true for every dialog whose values directly alter what is rendered on screen
     * so the user never edits blind behind a modal scrim.
     *
     * Note: [EditorDialog.Captions] is docked when captions already exist (style/template tuning)
     * and modal when no captions exist yet (the generate/import flow).
     */
    fun isDocked(dialog: EditorDialog?, hasCaptions: Boolean): Boolean = when (dialog) {
        null -> false
        is EditorDialog.ClipEffects,
        is EditorDialog.ClipAnimation,
        is EditorDialog.Speed,
        is EditorDialog.ClipMask,
        is EditorDialog.ChromaKey,
        is EditorDialog.OverlayPosition,
        is EditorDialog.TextPosition,
        is EditorDialog.MorphShapeEdit,
        is EditorDialog.BrushStrokeEdit,
        EditorDialog.NewsStudio -> true
        EditorDialog.Captions -> hasCaptions
        EditorDialog.Beats,
        is EditorDialog.Volume,
        is EditorDialog.SilenceCut,
        EditorDialog.Voiceover,
        EditorDialog.ExportQuality,
        EditorDialog.Canvas,
        is EditorDialog.Trim,
        is EditorDialog.Transform,
        is EditorDialog.Crop,
        is EditorDialog.FreezeFrame,
        is EditorDialog.OverlayTiming,
        is EditorDialog.TextTiming,
        is EditorDialog.Keyframes,
        is EditorDialog.TextEdit -> false
    }

    fun titleFor(dialog: EditorDialog): String = when (dialog) {
        is EditorDialog.ClipEffects -> "Effects & Color"
        is EditorDialog.ClipAnimation -> "Clip Animation"
        is EditorDialog.Speed -> "Speed & Ramp"
        is EditorDialog.ClipMask -> "Shape Mask"
        is EditorDialog.ChromaKey -> "Chroma Key"
        is EditorDialog.OverlayPosition -> "Overlay Position"
        is EditorDialog.TextPosition -> "Text Position"
        is EditorDialog.MorphShapeEdit -> "Morph Shape"
        is EditorDialog.BrushStrokeEdit -> "Brush Stroke"
        EditorDialog.Captions -> "Caption Style"
        EditorDialog.NewsStudio -> "Broadcast News"
        else -> "Editor"
    }
}

/**
 * Adds a subtle horizontal edge fade on horizontally scrollable rows so off-screen items
 * clearly signal "scroll for more" without ellipsizing chips.
 */
fun Modifier.horizontalEdgeFade(
    edgeWidth: Dp = 20.dp,
    fadeStart: Boolean = false,
    fadeEnd: Boolean = true,
): Modifier = this
    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithContent {
        drawContent()
        val widthPx = size.width
        if (widthPx <= 1f) return@drawWithContent
        val fadeFrac = (edgeWidth.toPx() / widthPx).coerceIn(0.02f, 0.25f)
        val stops = buildList {
            if (fadeStart) {
                add(0f to Color.Transparent)
                add(fadeFrac to Color.Black)
            } else {
                add(0f to Color.Black)
            }
            if (fadeEnd) {
                add((1f - fadeFrac) to Color.Black)
                add(1f to Color.Transparent)
            } else {
                add(1f to Color.Black)
            }
        }
        drawRect(
            brush = Brush.horizontalGradient(colorStops = stops.toTypedArray()),
            blendMode = BlendMode.DstIn,
        )
    }

/**
 * Non-modal docked panel rendered below the live video preview (<= ~45% height).
 * Keeps the preview stage, transport controls, and RUN-1 direct manipulation live.
 * Supports Back button and header swipe-down dismissal, fixed header, scrollable body,
 * optional fixed footer, and navigation-bar/IME insets.
 */
@Composable
internal fun DockedEditorPanel(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    BackHandler(onBack = onDismiss)
    var dragAccumPx by remember { mutableFloatStateOf(0f) }
    // Density-aware swipe-down-to-close threshold: raw 72px would demand a ~3x longer physical
    // drag on high-density screens vs mdpi, so resolve 72dp to device pixels once per composition.
    val swipeDownToClosePx = with(LocalDensity.current) { 72.dp.toPx() }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 4.dp,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Fixed Header with drag handle (swipe-down closes) + title + >=48dp Done button
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(onDismiss) {
                        detectVerticalDragGestures(
                            onDragStart = { dragAccumPx = 0f },
                            onDragEnd = {
                                if (dragAccumPx > swipeDownToClosePx) onDismiss()
                                dragAccumPx = 0f
                            },
                            onDragCancel = { dragAccumPx = 0f },
                            onVerticalDrag = { _, dragAmount ->
                                if (dragAmount > 0f) dragAccumPx += dragAmount
                            },
                        )
                    }
                    .padding(horizontal = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close $title",
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            // Body slot (controls its own scroll or pinned tabs)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                content = content,
            )

            if (footer != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    footer()
                }
            }
        }
    }
}

/**
 * Pure slider reset and numeric-entry parsing helpers (unit-tested in EditorUiPolishTest).
 */
object PrecisionSliderMath {
    fun isAtDefault(value: Float, defaultValue: Float, epsilon: Float = 0.005f): Boolean =
        abs(value - defaultValue) <= epsilon

    fun parseAndClamp(rawText: String, range: ClosedFloatingPointRange<Float>, displayMultiplier: Float = 1f): Float? {
        val parsed = rawText.trim().replace("%", "").replace("°", "").toFloatOrNull() ?: return null
        if (!parsed.isFinite()) return null
        val scaled = if (abs(displayMultiplier) > 1e-6f) parsed / displayMultiplier else parsed
        return scaled.coerceIn(range.start, range.endInclusive)
    }
}

/**
 * Shared precision slider row used across Effects & Color, Position, and Caption Style panels:
 * - Zero/default state is visually distinct (muted value pill & neutral track) from active state (primary accent).
 * - Double-tap the row to reset to [defaultValue] immediately.
 * - Tap the numeric value badge to enter an exact value via keyboard (when [allowNumericEntry] is true).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PrecisionSliderRow(
    label: String,
    value: Float,
    defaultValue: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit = {},
    displayMultiplier: Float = 1f,
    valueUnitSuffix: String = "",
    allowNumericEntry: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val isActive = !PrecisionSliderMath.isAtDefault(value, defaultValue)
    var showNumericDialog by remember { mutableStateOf(false) }
    var numericInput by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = {},
                onDoubleClick = {
                    if (isActive) {
                        onValueChange(defaultValue)
                        onValueChangeFinished()
                    }
                },
            )
            .padding(vertical = 2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isActive) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (isActive) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                },
                modifier = Modifier
                    .defaultMinSize(minWidth = 52.dp, minHeight = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .then(
                        if (allowNumericEntry) {
                            Modifier
                                .clickable(role = Role.Button) {
                                    val displayVal = value * displayMultiplier
                                    numericInput = if (abs(displayVal - displayVal.toInt()) < 0.05f) {
                                        displayVal.toInt().toString()
                                    } else {
                                        String.format(Locale.US, "%.2f", displayVal)
                                    }
                                    showNumericDialog = true
                                }
                                .semantics { contentDescription = "Edit $label value $valueText" }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = valueText,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                        color = if (isActive) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }

        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                activeTrackColor = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }

    if (showNumericDialog) {
        AlertDialog(
            onDismissRequest = { showNumericDialog = false },
            title = { Text("Set $label") },
            text = {
                OutlinedTextField(
                    value = numericInput,
                    onValueChange = { numericInput = it },
                    singleLine = true,
                    suffix = if (valueUnitSuffix.isNotEmpty()) {
                        { Text(valueUnitSuffix) }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (range.start < 0f) KeyboardType.Text else KeyboardType.Decimal,
                    ),
                    supportingText = {
                        val minDisp = (range.start * displayMultiplier).toInt()
                        val maxDisp = (range.endInclusive * displayMultiplier).toInt()
                        Text("Range: $minDisp..$maxDisp$valueUnitSuffix (double-tap row to reset)")
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val clamped = PrecisionSliderMath.parseAndClamp(numericInput, range, displayMultiplier)
                        if (clamped != null) {
                            onValueChange(clamped)
                            onValueChangeFinished()
                        }
                        showNumericDialog = false
                    },
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Apply")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNumericDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

/**
 * Pure, unit-testable rotation slider normalization matching Clip.rotationDegrees (Int 0..359)
 * and CaptionStyle.rotationDegrees (Float -180..180) (P2).
 */
object RotationSliderMath {
    fun normalizeOverlayTextDegrees(rawDegrees: Float): Int {
        if (!rawDegrees.isFinite()) return 0
        val rounded = rawDegrees.roundToInt()
        return ((rounded % 360) + 360) % 360
    }

    fun normalizeCaptionDegrees(rawDegrees: Float): Float {
        if (!rawDegrees.isFinite()) return 0f
        return rawDegrees.coerceIn(-180f, 180f)
    }
}
