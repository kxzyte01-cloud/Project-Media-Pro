package com.projectmediapro.app.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.projectmediapro.app.R
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipAnimationConfig
import com.projectmediapro.core.model.ClipInAnimation
import com.projectmediapro.core.model.ClipLoopAnimation
import com.projectmediapro.core.model.ClipOutAnimation
import com.projectmediapro.core.model.TimelineSanitizer
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Docked dark-studio panel for configuring In / Out / Loop clip animation presets
 * using visual [EditorThumbnailCard]s while the live editor preview remains visible above.
 */
@Composable
internal fun ClipAnimationSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
    showEmbeddedHeader: Boolean = false,
) {
    val clipDurationMs = TimelineSanitizer.effectiveDurationMs(clip).coerceAtLeast(200L)
    val initial = remember(clip.id, clip.animation) {
        (clip.animation ?: ClipAnimationConfig()).sanitized(clipDurationMs)
    }

    var activeTab by remember(clip.id) { mutableIntStateOf(0) } // 0 = In, 1 = Out, 2 = Loop
    var inPreset by remember(clip.id, clip.animation) { mutableStateOf(initial.inPreset) }
    var inDurationMs by remember(clip.id, clip.animation) { mutableFloatStateOf(initial.inDurationMs.toFloat()) }
    var outPreset by remember(clip.id, clip.animation) { mutableStateOf(initial.outPreset) }
    var outDurationMs by remember(clip.id, clip.animation) { mutableFloatStateOf(initial.outDurationMs.toFloat()) }
    var loopPreset by remember(clip.id, clip.animation) { mutableStateOf(initial.loopPreset) }
    var loopSpeed by remember(clip.id, clip.animation) { mutableFloatStateOf(initial.loopSpeed) }
    var loopIntensity by remember(clip.id, clip.animation) { mutableFloatStateOf(initial.loopIntensity) }

    val draftConfig = ClipAnimationConfig(
        inPreset = inPreset,
        inDurationMs = inDurationMs.roundToLong(),
        outPreset = outPreset,
        outDurationMs = outDurationMs.roundToLong(),
        loopPreset = loopPreset,
        loopSpeed = loopSpeed,
        loopIntensity = loopIntensity,
    ).sanitized(clipDurationMs)

    val maxSingleDurationMs = clipDurationMs.coerceIn(ClipAnimationConfig.MIN_IN_OUT_MS, ClipAnimationConfig.MAX_IN_OUT_MS)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showEmbeddedHeader) {
            SheetHeaderRow(
                title = stringResource(R.string.editor_animation_title),
                onDismiss = onDismiss,
            )
        }

        // 3-tab selector: In / Out / Loop
        val tabs = listOf(
            Triple(0, stringResource(R.string.editor_animation_tab_in), inPreset != ClipInAnimation.NONE),
            Triple(1, stringResource(R.string.editor_animation_tab_out), outPreset != ClipOutAnimation.NONE),
            Triple(2, stringResource(R.string.editor_animation_tab_loop), loopPreset != ClipLoopAnimation.NONE),
        )
        val activeStateText = stringResource(R.string.editor_animation_tab_active)
        TabRow(
            selectedTabIndex = activeTab,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.primary,
            modifier = Modifier.fillMaxWidth(),
        ) {
            for ((index, label, isActive) in tabs) {
                Tab(
                    selected = activeTab == index,
                    onClick = { activeTab = index },
                    text = {
                        Text(
                            text = if (isActive) "$label •" else label,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                        )
                    },
                    modifier = Modifier.semantics {
                        if (isActive) stateDescription = activeStateText
                    },
                )
            }
        }

        when (activeTab) {
            0 -> {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalEdgeFade(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(items = ClipInAnimation.entries, key = { "in_${it.name}" }) { preset ->
                        val label = inPresetLabel(preset)
                        EditorThumbnailCard(
                            spec = EditorThumbnailCatalog.forInAnimation(preset, label),
                            selected = inPreset == preset,
                            onClick = { inPreset = preset },
                        )
                    }
                }
                if (inPreset != ClipInAnimation.NONE) {
                    PrecisionSliderRow(
                        label = stringResource(R.string.editor_animation_in_duration),
                        valueText = String.format(Locale.US, "%.2fs", draftConfig.inDurationMs / 1_000f),
                        value = draftConfig.inDurationMs.toFloat().coerceIn(
                            ClipAnimationConfig.MIN_IN_OUT_MS.toFloat(),
                            maxSingleDurationMs.toFloat(),
                        ),
                        defaultValue = ClipAnimationConfig.DEFAULT_IN_OUT_MS.toFloat()
                            .coerceIn(ClipAnimationConfig.MIN_IN_OUT_MS.toFloat(), maxSingleDurationMs.toFloat()),
                        range = ClipAnimationConfig.MIN_IN_OUT_MS.toFloat()..maxSingleDurationMs.toFloat(),
                        displayMultiplier = 0.001f,
                        valueUnitSuffix = "s",
                        onValueChange = { inDurationMs = it },
                    )
                }
            }

            1 -> {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalEdgeFade(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(items = ClipOutAnimation.entries, key = { "out_${it.name}" }) { preset ->
                        val label = outPresetLabel(preset)
                        EditorThumbnailCard(
                            spec = EditorThumbnailCatalog.forOutAnimation(preset, label),
                            selected = outPreset == preset,
                            onClick = { outPreset = preset },
                        )
                    }
                }
                if (outPreset != ClipOutAnimation.NONE) {
                    PrecisionSliderRow(
                        label = stringResource(R.string.editor_animation_out_duration),
                        valueText = String.format(Locale.US, "%.2fs", draftConfig.outDurationMs / 1_000f),
                        value = draftConfig.outDurationMs.toFloat().coerceIn(
                            ClipAnimationConfig.MIN_IN_OUT_MS.toFloat(),
                            maxSingleDurationMs.toFloat(),
                        ),
                        defaultValue = ClipAnimationConfig.DEFAULT_IN_OUT_MS.toFloat()
                            .coerceIn(ClipAnimationConfig.MIN_IN_OUT_MS.toFloat(), maxSingleDurationMs.toFloat()),
                        range = ClipAnimationConfig.MIN_IN_OUT_MS.toFloat()..maxSingleDurationMs.toFloat(),
                        displayMultiplier = 0.001f,
                        valueUnitSuffix = "s",
                        onValueChange = { outDurationMs = it },
                    )
                }
            }

            else -> {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalEdgeFade(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(items = ClipLoopAnimation.entries, key = { "loop_${it.name}" }) { preset ->
                        val label = loopPresetLabel(preset)
                        EditorThumbnailCard(
                            spec = EditorThumbnailCatalog.forLoopAnimation(preset, label),
                            selected = loopPreset == preset,
                            onClick = { loopPreset = preset },
                        )
                    }
                }
                if (loopPreset != ClipLoopAnimation.NONE) {
                    if (loopPreset != ClipLoopAnimation.KEN_BURNS) {
                        PrecisionSliderRow(
                            label = stringResource(R.string.editor_animation_loop_speed),
                            valueText = String.format(Locale.US, "%.2fx", loopSpeed),
                            value = loopSpeed,
                            defaultValue = 1f,
                            range = ClipAnimationConfig.MIN_LOOP_SPEED..ClipAnimationConfig.MAX_LOOP_SPEED,
                            displayMultiplier = 1f,
                            valueUnitSuffix = "x",
                            onValueChange = { loopSpeed = it },
                        )
                    }
                    PrecisionSliderRow(
                        label = stringResource(R.string.editor_animation_loop_intensity),
                        valueText = "${(loopIntensity * 100f).roundToInt()}%",
                        value = loopIntensity,
                        defaultValue = 0.5f,
                        range = ClipAnimationConfig.MIN_LOOP_INTENSITY..ClipAnimationConfig.MAX_LOOP_INTENSITY,
                        displayMultiplier = 100f,
                        valueUnitSuffix = "%",
                        onValueChange = { loopIntensity = it },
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
                    inPreset = ClipInAnimation.NONE
                    outPreset = ClipOutAnimation.NONE
                    loopPreset = ClipLoopAnimation.NONE
                    onEvent(EditorEvent.ApplyClipAnimation(null))
                    onDismiss()
                },
                enabled = !draftConfig.isIdentity || clip.hasActiveAnimation,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.editor_animation_clear), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Button(
                onClick = {
                    onEvent(EditorEvent.ApplyClipAnimation(draftConfig.takeUnless { it.isIdentity }))
                    onDismiss()
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.editor_animation_apply), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun inPresetLabel(preset: ClipInAnimation): String = stringResource(
    when (preset) {
        ClipInAnimation.NONE -> R.string.editor_anim_none
        ClipInAnimation.FADE_IN -> R.string.editor_anim_in_fade
        ClipInAnimation.POP_IN -> R.string.editor_anim_in_pop
        ClipInAnimation.SLIDE_UP -> R.string.editor_anim_in_slide_up
        ClipInAnimation.SLIDE_LEFT -> R.string.editor_anim_in_slide_left
        ClipInAnimation.ZOOM_IN -> R.string.editor_anim_in_zoom
        ClipInAnimation.SWING_IN -> R.string.editor_anim_in_swing
        ClipInAnimation.SPRING_POP -> R.string.editor_anim_in_spring_pop
        ClipInAnimation.ELASTIC_DROP -> R.string.editor_anim_in_elastic_drop
        ClipInAnimation.WHIP_SPRING -> R.string.editor_anim_in_whip_spring
    },
)

@Composable
private fun outPresetLabel(preset: ClipOutAnimation): String = stringResource(
    when (preset) {
        ClipOutAnimation.NONE -> R.string.editor_anim_none
        ClipOutAnimation.FADE_OUT -> R.string.editor_anim_out_fade
        ClipOutAnimation.POP_OUT -> R.string.editor_anim_out_pop
        ClipOutAnimation.SLIDE_DOWN -> R.string.editor_anim_out_slide_down
        ClipOutAnimation.SLIDE_RIGHT -> R.string.editor_anim_out_slide_right
        ClipOutAnimation.ZOOM_OUT -> R.string.editor_anim_out_zoom
        ClipOutAnimation.SWING_OUT -> R.string.editor_anim_out_swing
        ClipOutAnimation.SPRING_OUT -> R.string.editor_anim_out_spring_out
        ClipOutAnimation.ELASTIC_DROP_OUT -> R.string.editor_anim_out_elastic_drop
        ClipOutAnimation.WHIP_SPRING_OUT -> R.string.editor_anim_out_whip_spring
    },
)

@Composable
private fun loopPresetLabel(preset: ClipLoopAnimation): String = stringResource(
    when (preset) {
        ClipLoopAnimation.NONE -> R.string.editor_anim_none
        ClipLoopAnimation.FLOAT -> R.string.editor_anim_loop_float
        ClipLoopAnimation.PULSE -> R.string.editor_anim_loop_pulse
        ClipLoopAnimation.SWAY -> R.string.editor_anim_loop_sway
        ClipLoopAnimation.SHAKE -> R.string.editor_anim_loop_shake
        ClipLoopAnimation.BOUNCE -> R.string.editor_anim_loop_bounce
        ClipLoopAnimation.KEN_BURNS -> R.string.editor_anim_loop_ken_burns
        ClipLoopAnimation.HEARTBEAT -> R.string.editor_anim_loop_heartbeat
        ClipLoopAnimation.ORBIT -> R.string.editor_anim_loop_orbit
    },
)
