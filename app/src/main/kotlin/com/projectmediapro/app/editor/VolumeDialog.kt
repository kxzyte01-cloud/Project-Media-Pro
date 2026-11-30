package com.projectmediapro.app.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.projectmediapro.app.R
import com.projectmediapro.core.designsystem.theme.MediaProSpacing
import com.projectmediapro.core.model.AudioEnhanceConfig
import com.projectmediapro.core.model.AudioEqPreset
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.MuffledSweepConfig
import com.projectmediapro.core.model.MuffledSweepMode
import com.projectmediapro.core.model.ProjectTimeline
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private const val STEP_PERCENT = 5
private const val MAX_PERCENT = 200
private const val SLIDER_STEPS = (MAX_PERCENT / STEP_PERCENT) - 1
private val AUDIO_FADE_PRESETS_MS = listOf(0L, 500L, 1_000L, 2_000L)
private val MUFFLED_TRANSITION_PRESETS_MS = listOf(400L, 800L, 1_500L)
private const val MUFFLED_CUTOFF_STEP_HZ = 50
private const val MUFFLED_TIME_STEP_MS = 100L

/**
 * Splits a slider percentage into `(volume, audioBoost)` matching [ProjectTimeline.setClipAudioMix]'s
 * canonical invariant: boost is only active at full volume (`volume == 1.0f`); below 100%,
 * `audioBoost` is [Clip.DEFAULT_AUDIO_BOOST].
 */
private fun splitGainCanonical(percent: Int): Pair<Float, Float> {
    val clamped = percent.coerceIn(0, MAX_PERCENT)
    return if (clamped > 100) {
        1.0f to (clamped / 100f).coerceIn(Clip.DEFAULT_AUDIO_BOOST, Clip.MAX_AUDIO_BOOST)
    } else {
        (clamped / 100f).coerceIn(0f, 1f) to Clip.DEFAULT_AUDIO_BOOST
    }
}

private fun gainToPercent(gain: Float): Int =
    ((gain * 100f / STEP_PERCENT).roundToInt() * STEP_PERCENT).coerceIn(0, MAX_PERCENT)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VolumeDialog(
    clip: Clip,
    isAudioTrack: Boolean = false,
    onConfirm: (
        volume: Float,
        audioBoost: Float,
        fadeInMs: Long,
        fadeOutMs: Long,
        audioEnhance: AudioEnhanceConfig,
    ) -> Unit,
    onDismiss: () -> Unit,
    onApplyToAll: ((
        volume: Float,
        audioBoost: Float,
        fadeInMs: Long,
        fadeOutMs: Long,
        audioEnhance: AudioEnhanceConfig,
    ) -> Unit)? = null,
) {
    val clipDurationMs = ProjectTimeline.effectiveDurationMs(clip).coerceAtLeast(500L)
    val sourceVolume = ProjectTimeline.sanitizeVolume(clip.volume)
    val sourceBoost = ProjectTimeline.sanitizeAudioBoost(clip.audioBoost)
        .coerceIn(Clip.DEFAULT_AUDIO_BOOST, Clip.MAX_AUDIO_BOOST)
    // Seed from effectiveVolume so a clip muted via ToggleSelectedMute opens at 0% / "Unmute"
    // instead of showing its stored pre-mute volume as if it were audible.
    val initialPercent = gainToPercent(clip.effectiveVolume * sourceBoost)
    val unmutePercent = gainToPercent(
        ProjectTimeline.sanitizeVolume(clip.volumeBeforeMute) * sourceBoost,
    ).takeIf { it > 0 } ?: 100
    val maxFadeMs = (clipDurationMs / 2L)
        .coerceIn(0L, Clip.MAX_AUDIO_FADE_MS)
    val initialEnhance = clip.audioEnhance ?: AudioEnhanceConfig()
    val initialMuffle = (initialEnhance.muffledSweep ?: MuffledSweepConfig()).sanitized(clipDurationMs)
    var percent by rememberSaveable(clip.id, initialPercent) { mutableIntStateOf(initialPercent) }
    // While false, Apply re-emits the clip's exact stored mix, bypassing the slider's 5% quantization.
    var gainTouched by rememberSaveable(clip.id, initialPercent) { mutableStateOf(false) }
    var fadeInMs by rememberSaveable(clip.id, clip.audioFadeInMs) {
        mutableLongStateOf(clip.audioFadeInMs.coerceIn(0L, maxFadeMs))
    }
    var fadeOutMs by rememberSaveable(clip.id, clip.audioFadeOutMs) {
        mutableLongStateOf(clip.audioFadeOutMs.coerceIn(0L, maxFadeMs))
    }
    var eqPresetName by rememberSaveable(clip.id, initialEnhance.eqPreset.name) {
        mutableStateOf(initialEnhance.eqPreset.name)
    }
    var noiseGateEnabled by rememberSaveable(clip.id, initialEnhance.noiseGateEnabled) {
        mutableStateOf(initialEnhance.noiseGateEnabled)
    }
    var autoDuckEnabled by rememberSaveable(clip.id, initialEnhance.autoDuckMusicEnabled) {
        mutableStateOf(initialEnhance.autoDuckMusicEnabled)
    }
    var muffledModeName by rememberSaveable(clip.id, initialMuffle.mode.name) {
        mutableStateOf(initialMuffle.mode.name)
    }
    var muffledStartMs by rememberSaveable(clip.id, initialMuffle.startMs) {
        mutableLongStateOf(initialMuffle.startMs.coerceIn(0L, clipDurationMs))
    }
    var muffledEndMs by rememberSaveable(clip.id, initialMuffle.endMs) {
        mutableLongStateOf(initialMuffle.endMs.coerceIn(0L, clipDurationMs))
    }
    var muffledCutoffHz by rememberSaveable(clip.id, initialMuffle.cutoffHz) {
        mutableIntStateOf(
            initialMuffle.cutoffHz.coerceIn(
                MuffledSweepConfig.MIN_CUTOFF_HZ,
                MuffledSweepConfig.MAX_CUTOFF_HZ,
            ),
        )
    }
    var muffledTransitionMs by rememberSaveable(clip.id, initialMuffle.transitionMs) {
        mutableLongStateOf(
            initialMuffle.transitionMs.coerceIn(
                MuffledSweepConfig.MIN_TRANSITION_MS,
                MuffledSweepConfig.MAX_TRANSITION_MS,
            ),
        )
    }
    val selectedEq = AudioEqPreset.entries.firstOrNull { it.name == eqPresetName } ?: AudioEqPreset.NONE
    val selectedMuffleMode = MuffledSweepMode.entries.firstOrNull { it.name == muffledModeName }
        ?: MuffledSweepMode.OFF
    val isMuted = percent == 0
    val readoutText = when {
        isMuted -> stringResource(R.string.editor_volume_muted)
        percent > 100 -> stringResource(R.string.editor_volume_boost_value, percent)
        else -> stringResource(R.string.editor_volume_value, percent)
    }

    fun buildPayload(
        target: (Float, Float, Long, Long, AudioEnhanceConfig) -> Unit,
    ) {
        val (vol, boost) = when {
            !gainTouched && clip.muted -> 0f to Clip.DEFAULT_AUDIO_BOOST
            !gainTouched -> sourceVolume to sourceBoost
            else -> splitGainCanonical(percent)
        }
        val muffledConfig = if (selectedMuffleMode == MuffledSweepMode.OFF) {
            null
        } else {
            MuffledSweepConfig(
                mode = selectedMuffleMode,
                startMs = if (selectedMuffleMode == MuffledSweepMode.MIDDLE) muffledStartMs else 0L,
                endMs = muffledEndMs,
                cutoffHz = muffledCutoffHz,
                transitionMs = muffledTransitionMs,
            ).sanitized(clipDurationMs)
        }
        val enhance = AudioEnhanceConfig(
            eqPreset = selectedEq,
            noiseGateEnabled = noiseGateEnabled,
            autoDuckMusicEnabled = if (isAudioTrack) autoDuckEnabled else false,
            muffledSweep = muffledConfig,
        )
        target(vol, boost, fadeInMs.coerceIn(0L, maxFadeMs), fadeOutMs.coerceIn(0L, maxFadeMs), enhance)
    }

    EditorSliderDialog(
        title = stringResource(R.string.editor_volume_title),
        readoutText = readoutText,
        confirmLabel = stringResource(R.string.editor_apply),
        isConfirmEnabled = true,
        onConfirm = { buildPayload(onConfirm) },
        onDismiss = onDismiss,
        secondaryConfirmLabel = if (onApplyToAll != null) stringResource(R.string.editor_apply_to_all) else null,
        onSecondaryConfirm = onApplyToAll?.let { cb -> { buildPayload(cb) } },
    ) {
        Slider(
            value = percent.toFloat(),
            onValueChange = { raw ->
                val snapped = ((raw / STEP_PERCENT).roundToInt() * STEP_PERCENT).coerceIn(0, MAX_PERCENT)
                if (snapped != percent) {
                    percent = snapped
                    gainTouched = true
                }
            },
            valueRange = 0f..MAX_PERCENT.toFloat(),
            steps = SLIDER_STEPS,
            modifier = Modifier.fillMaxWidth(),
        )
        if (percent > 100) {
            Text(
                text = stringResource(R.string.editor_volume_limiter_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(modifier = Modifier.height(MediaProSpacing.ExtraSmall))
        }
        Spacer(modifier = Modifier.height(MediaProSpacing.Small))
        Text(
            text = stringResource(R.string.editor_audio_fade_in_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(MediaProSpacing.ExtraSmall),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            AUDIO_FADE_PRESETS_MS.forEach { presetMs ->
                FilterChip(
                    selected = fadeInMs == presetMs,
                    enabled = presetMs == 0L || presetMs <= maxFadeMs,
                    onClick = { fadeInMs = presetMs },
                    label = { Text(text = formatFadeChipLabel(presetMs)) },
                )
            }
        }
        Spacer(modifier = Modifier.height(MediaProSpacing.ExtraSmall))
        Text(
            text = stringResource(R.string.editor_audio_fade_out_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(MediaProSpacing.ExtraSmall),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            AUDIO_FADE_PRESETS_MS.forEach { presetMs ->
                FilterChip(
                    selected = fadeOutMs == presetMs,
                    enabled = presetMs == 0L || presetMs <= maxFadeMs,
                    onClick = { fadeOutMs = presetMs },
                    label = { Text(text = formatFadeChipLabel(presetMs)) },
                )
            }
        }
        Spacer(modifier = Modifier.height(MediaProSpacing.Small))
        Text(
            text = stringResource(R.string.editor_audio_eq_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(MediaProSpacing.ExtraSmall),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            AudioEqPreset.entries.forEach { preset ->
                FilterChip(
                    selected = selectedEq == preset,
                    onClick = { eqPresetName = preset.name },
                    label = { Text(text = stringResource(eqPresetLabelRes(preset))) },
                )
            }
        }
        Spacer(modifier = Modifier.height(MediaProSpacing.Small))
        Text(
            text = stringResource(R.string.editor_audio_muffled_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(MediaProSpacing.ExtraSmall),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            MuffledSweepMode.entries.forEach { mode ->
                FilterChip(
                    selected = selectedMuffleMode == mode,
                    onClick = {
                        muffledModeName = mode.name
                        when (mode) {
                            MuffledSweepMode.INTRO -> {
                                muffledStartMs = 0L
                                if (muffledEndMs <= 0L || muffledEndMs >= clipDurationMs) {
                                    muffledEndMs = (clipDurationMs * 3L / 10L)
                                        .coerceIn(500L.coerceAtMost(clipDurationMs), clipDurationMs)
                                }
                            }
                            MuffledSweepMode.MIDDLE -> {
                                if (muffledStartMs <= 0L || muffledStartMs >= muffledEndMs) {
                                    muffledStartMs = (clipDurationMs * 3L / 10L).coerceIn(0L, clipDurationMs)
                                    muffledEndMs = (clipDurationMs * 65L / 100L).coerceIn(muffledStartMs, clipDurationMs)
                                }
                            }
                            MuffledSweepMode.OFF, MuffledSweepMode.FULL -> Unit
                        }
                    },
                    label = { Text(text = stringResource(muffledModeLabelRes(mode))) },
                )
            }
        }
        if (selectedMuffleMode != MuffledSweepMode.OFF) {
            Spacer(modifier = Modifier.height(MediaProSpacing.ExtraSmall))
            Text(
                text = stringResource(R.string.editor_audio_muffled_cutoff_value, muffledCutoffHz),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = muffledCutoffHz.toFloat(),
                onValueChange = { raw ->
                    val snapped = ((raw / MUFFLED_CUTOFF_STEP_HZ).roundToInt() * MUFFLED_CUTOFF_STEP_HZ)
                    muffledCutoffHz = snapped.coerceIn(
                        MuffledSweepConfig.MIN_CUTOFF_HZ,
                        MuffledSweepConfig.MAX_CUTOFF_HZ,
                    )
                },
                valueRange = MuffledSweepConfig.MIN_CUTOFF_HZ.toFloat()..MuffledSweepConfig.MAX_CUTOFF_HZ.toFloat(),
                modifier = Modifier.fillMaxWidth(),
            )
            if (selectedMuffleMode == MuffledSweepMode.MIDDLE) {
                Text(
                    text = stringResource(R.string.editor_audio_muffled_start_value, formatSecondsTenths(muffledStartMs)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = muffledStartMs.toFloat(),
                    onValueChange = { raw ->
                        val snapped = ((raw / MUFFLED_TIME_STEP_MS).roundToLong() * MUFFLED_TIME_STEP_MS)
                            .coerceIn(0L, clipDurationMs)
                        muffledStartMs = snapped
                        if (muffledEndMs < snapped) {
                            muffledEndMs = snapped
                        }
                    },
                    valueRange = 0f..clipDurationMs.toFloat(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (selectedMuffleMode == MuffledSweepMode.INTRO || selectedMuffleMode == MuffledSweepMode.MIDDLE) {
                val endLabelRes = if (selectedMuffleMode == MuffledSweepMode.INTRO) {
                    R.string.editor_audio_muffled_until_value
                } else {
                    R.string.editor_audio_muffled_end_value
                }
                Text(
                    text = stringResource(endLabelRes, formatSecondsTenths(muffledEndMs)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = muffledEndMs.toFloat(),
                    onValueChange = { raw ->
                        val minEnd = if (selectedMuffleMode == MuffledSweepMode.MIDDLE) muffledStartMs else 0L
                        val snapped = ((raw / MUFFLED_TIME_STEP_MS).roundToLong() * MUFFLED_TIME_STEP_MS)
                            .coerceIn(minEnd, clipDurationMs)
                        muffledEndMs = snapped
                    },
                    valueRange = 0f..clipDurationMs.toFloat(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.editor_audio_muffled_sweep_label),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(MediaProSpacing.ExtraSmall),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    MUFFLED_TRANSITION_PRESETS_MS.forEach { presetMs ->
                        FilterChip(
                            selected = muffledTransitionMs == presetMs,
                            onClick = { muffledTransitionMs = presetMs },
                            label = { Text(text = formatSweepChipLabel(presetMs)) },
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(MediaProSpacing.ExtraSmall))
        VolumeToggleRow(
            label = stringResource(R.string.editor_audio_noise_gate_label),
            checked = noiseGateEnabled,
            onCheckedChange = { noiseGateEnabled = it },
        )
        if (isAudioTrack) {
            VolumeToggleRow(
                label = stringResource(R.string.editor_audio_auto_duck_label),
                checked = autoDuckEnabled,
                onCheckedChange = { autoDuckEnabled = it },
            )
        }
        Spacer(modifier = Modifier.height(MediaProSpacing.Small))
        val hasCustomMix = percent != 100 ||
            clip.muted ||
            sourceVolume != 1f ||
            sourceBoost != Clip.DEFAULT_AUDIO_BOOST ||
            fadeInMs > 0L ||
            fadeOutMs > 0L ||
            selectedEq != AudioEqPreset.NONE ||
            selectedMuffleMode != MuffledSweepMode.OFF ||
            noiseGateEnabled ||
            (isAudioTrack && autoDuckEnabled)
        Row(
            horizontalArrangement = Arrangement.spacedBy(MediaProSpacing.Small),
            modifier = Modifier.fillMaxWidth(),
        ) {
            EditorOutlinedButton(
                label = stringResource(
                    if (isMuted) R.string.editor_volume_unmute else R.string.editor_volume_mute,
                ),
                enabled = true,
                tone = if (isMuted) EditorButtonTone.Primary else EditorButtonTone.Default,
                onClick = {
                    gainTouched = true
                    percent = if (isMuted) {
                        if (clip.muted) unmutePercent else 100
                    } else {
                        0
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp),
            )
            if (hasCustomMix) {
                EditorOutlinedButton(
                    label = stringResource(R.string.editor_effects_reset),
                    enabled = true,
                    onClick = {
                        gainTouched = true
                        percent = 100
                        fadeInMs = 0L
                        fadeOutMs = 0L
                        eqPresetName = AudioEqPreset.NONE.name
                        muffledModeName = MuffledSweepMode.OFF.name
                        muffledStartMs = 0L
                        muffledEndMs = MuffledSweepConfig.DEFAULT_END_MS.coerceAtMost(clipDurationMs)
                        muffledCutoffHz = MuffledSweepConfig.DEFAULT_CUTOFF_HZ
                        muffledTransitionMs = MuffledSweepConfig.DEFAULT_TRANSITION_MS
                        noiseGateEnabled = false
                        autoDuckEnabled = false
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp),
                )
            }
        }
    }
}

@StringRes
private fun eqPresetLabelRes(preset: AudioEqPreset): Int = when (preset) {
    AudioEqPreset.NONE -> R.string.editor_audio_eq_none
    AudioEqPreset.VOCAL_CLARITY -> R.string.editor_audio_eq_vocal_clarity
    AudioEqPreset.BASS_BOOST -> R.string.editor_audio_eq_bass_boost
    AudioEqPreset.STUDIO_WARMTH -> R.string.editor_audio_eq_studio_warmth
    AudioEqPreset.LOFI_RADIO -> R.string.editor_audio_eq_lofi_radio
}

@StringRes
private fun muffledModeLabelRes(mode: MuffledSweepMode): Int = when (mode) {
    MuffledSweepMode.OFF -> R.string.editor_audio_muffled_off
    MuffledSweepMode.INTRO -> R.string.editor_audio_muffled_intro
    MuffledSweepMode.MIDDLE -> R.string.editor_audio_muffled_middle
    MuffledSweepMode.FULL -> R.string.editor_audio_muffled_full
}

@Composable
private fun formatFadeChipLabel(ms: Long): String = when (ms) {
    0L -> stringResource(R.string.editor_audio_fade_off)
    500L -> stringResource(R.string.editor_audio_fade_half_s)
    1_000L -> stringResource(R.string.editor_audio_fade_1s)
    else -> stringResource(R.string.editor_audio_fade_2s)
}

@Composable
private fun formatSweepChipLabel(ms: Long): String = when (ms) {
    400L -> stringResource(R.string.editor_audio_muffled_sweep_fast)
    800L -> stringResource(R.string.editor_audio_muffled_sweep_smooth)
    else -> stringResource(R.string.editor_audio_muffled_sweep_slow)
}

private fun formatSecondsTenths(ms: Long): String {
    val tenths = (ms.coerceAtLeast(0L) / 100L)
    return "${tenths / 10}.${tenths % 10}s"
}

@Composable
private fun VolumeToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}
