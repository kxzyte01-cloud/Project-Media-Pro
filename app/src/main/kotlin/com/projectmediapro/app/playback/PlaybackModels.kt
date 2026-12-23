package com.projectmediapro.app.playback


import com.projectmediapro.app.playback.dsp.AudioDspConfig
import com.projectmediapro.app.playback.effects.ChromaKeyParams
import com.projectmediapro.app.playback.effects.ColorGradeParams
import com.projectmediapro.app.playback.effects.CornerPinParams
import com.projectmediapro.app.playback.effects.CubeLutParams
import com.projectmediapro.app.playback.effects.GlowParams
import com.projectmediapro.app.playback.effects.RainGlassParams
import com.projectmediapro.app.playback.effects.AutoCutoutParams
import com.projectmediapro.app.playback.effects.DepthBlurParams
import com.projectmediapro.app.playback.effects.ShapeMaskParams
import com.projectmediapro.core.model.ClipAnimationConfig
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.SpeechWindowMs
import com.projectmediapro.core.model.SpeedRampEvaluator
import com.projectmediapro.core.model.SpeedRampPreset


/** Central sanitizers for every playback-side numeric input (NaN/Inf safe, hard clamps). */
object PlaybackSanitize {
    const val MIN_SPEED: Float = 0.1f
    const val MAX_SPEED: Float = 8.0f
    const val MIN_BOOST: Float = 1.0f
    const val MAX_BOOST: Float = 4.0f


    fun volume(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0f, 1f) else 1f


    fun speed(value: Float): Float =
        if (value.isFinite()) value.coerceIn(MIN_SPEED, MAX_SPEED) else 1f


    fun boost(value: Float): Float =
        if (value.isFinite()) value.coerceIn(MIN_BOOST, MAX_BOOST) else 1f


    fun rotationDegrees(value: Int): Int = ((value % 360) + 360) % 360


    fun frameRate(value: Float): Float =
        if (value.isFinite()) value.coerceIn(1f, 120f) else 30f




    fun saturatingAdd(a: Long, b: Long): Long {
        val sum = a + b
        return if (sum < 0L) Long.MAX_VALUE else sum
    }
}


/**
 * One sequential main-track segment. A blank [path] marks a missing/unhealthy media slot whose
 * timeline extent is preserved; the engine skips it in the player but keeps clock alignment.
 * Structural identity is URI/order/trim/still-duration ONLY — never volume, speed, grade or rain.
 */
data class PlaybackVideoSegment(
    val clipId: String,
    val path: String,
    val trimStartMs: Long,
    val trimEndMs: Long,
    val sourceDurationMs: Long,
    val isStillImage: Boolean,
    val stillDurationMs: Long,
    val playbackSpeed: Float,
    val speedRamp: SpeedRampPreset,
    val audio: AudioDspConfig,
    val grade: ColorGradeParams,
    val rain: RainGlassParams,
    val visualEffects: ClipVisualEffects? = null,
    val animation: ClipAnimationConfig? = null,
    val depthBlur: DepthBlurParams = DepthBlurParams.DISABLED,
    val autoCutout: AutoCutoutParams = AutoCutoutParams.DISABLED,
    val mask: ShapeMaskParams = ShapeMaskParams.DISABLED,
    val glow: GlowParams = GlowParams.DISABLED,
    val lut: CubeLutParams = CubeLutParams.DISABLED,
    val cornerPin: CornerPinParams = CornerPinParams.DISABLED,
) {
    val hasTransitions: Boolean
        get() = visualEffects?.hasGradeTransitions == true || (animation != null && !animation.isIdentity)

    val hasMorphCut: Boolean
        get() = visualEffects?.hasMorphCut == true

    val sourceSpanMs: Long
        get() = (trimEndMs - trimStartMs).coerceAtLeast(0L)


    val timelineDurationMs: Long
        get() = if (isStillImage) {
            stillDurationMs.coerceAtLeast(0L)
        } else {
            SpeedRampEvaluator.scaledDurationMs(
                sourceSpanMs = sourceSpanMs,
                baseSpeed = PlaybackSanitize.speed(playbackSpeed),
                preset = speedRamp,
            ).coerceAtLeast(0L)
        }


    val isPlayable: Boolean
        get() = path.isNotBlank() &&
            (if (isStillImage) stillDurationMs > 0L else sourceSpanMs > 0L)


    fun structuralKey(): List<Any?> = listOf(
        clipId, path, trimStartMs, trimEndMs, isStillImage, stillDurationMs,
    )
}


enum class AudioLaneKind { MUSIC, VOICEOVER, SFX }


/**
 * First-class positioned audio clip: [startTimeMs] is an absolute timeline position on its lane.
 * Gaps before/after are rendered as streaming silence in preview AND export (never back-to-back).
 */
data class PlaybackAudioClip(
    val clipId: String,
    val path: String,
    val startTimeMs: Long,
    val trimStartMs: Long,
    val trimEndMs: Long,
    val playbackSpeed: Float,
    val speedRamp: SpeedRampPreset,
    val audio: AudioDspConfig,
    val sourceDurationMs: Long = 0L,
) {
    val sourceSpanMs: Long
        get() = (trimEndMs - trimStartMs).coerceAtLeast(0L)


    val timelineDurationMs: Long
        get() = SpeedRampEvaluator.scaledDurationMs(
            sourceSpanMs = sourceSpanMs,
            baseSpeed = PlaybackSanitize.speed(playbackSpeed),
            preset = speedRamp,
        ).coerceAtLeast(0L)


    val isPlayable: Boolean
        get() = path.isNotBlank() && sourceSpanMs > 0L && timelineDurationMs > 0L


    fun structuralKey(): List<Any?> = listOf(
        clipId, path, startTimeMs, trimStartMs, trimEndMs, playbackSpeed, speedRamp,
    )
}


data class PlaybackLane(
    val kind: AudioLaneKind,
    val clips: List<PlaybackAudioClip>,
) {
    fun structuralKey(padToMs: Long): List<Any?> =
        listOf(kind, padToMs) + clips.map { it.structuralKey() }
}


/** Smooth GPU-keyed video PiP overlay preview target (full frame rate, pooled decoder). */
data class PlaybackPipClip(
    val clipId: String,
    val path: String,
    val startTimeMs: Long,
    val durationMs: Long,
    val trimStartMs: Long,
    val trimEndMs: Long,
    val playbackSpeed: Float,
    val volume: Float,
    val muted: Boolean,
    val chroma: ChromaKeyParams,
) {
    val endMs: Long
        get() = PlaybackSanitize.saturatingAdd(startTimeMs.coerceAtLeast(0L), durationMs.coerceAtLeast(0L))


    fun isVisibleAt(timelineMs: Long): Boolean =
        durationMs > 0L && timelineMs >= startTimeMs.coerceAtLeast(0L) && timelineMs < endMs


    fun structuralKey(): List<Any?> = listOf(
        clipId, path, startTimeMs, durationMs, trimStartMs, trimEndMs, playbackSpeed,
    )
}


/**
 * Immutable structural snapshot submitted by the editor controller. High-frequency values
 * (playhead, beat FX) never live here — they flow through the engine's isolated StateFlows.
 */
data class PlaybackTimeline(
    val videoSegments: List<PlaybackVideoSegment> = emptyList(),
    val audioLanes: List<PlaybackLane> = emptyList(),
    val pips: List<PlaybackPipClip> = emptyList(),
    val totalDurationMs: Long = 0L,
    val frameRate: Float = 30f,
    val speechWindows: List<SpeechWindowMs> = emptyList(),
) {
    fun videoStructuralKey(): List<Any?> = videoSegments.map { it.structuralKey() }




    val hasAnyPlayableContent: Boolean
        get() = videoSegments.any { it.isPlayable } ||
            audioLanes.any { lane -> lane.clips.any { it.isPlayable } }
}


/** Visible, user-facing playback diagnostic. Never swallowed; surfaced by the editor banner. */
data class PlaybackDiagnostic(
    val id: Long,
    val message: String,
    val fatal: Boolean,
)
