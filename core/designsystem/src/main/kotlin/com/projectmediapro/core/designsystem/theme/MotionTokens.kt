package com.projectmediapro.core.designsystem.theme

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * 5-dimension UI motion token system for Project Media Pro (OLED Dark Studio).
 *
 * Enforces open/close asymmetry:
 * - Exits run faster than entrances (~62% of enter duration) so dismissals feel crisp.
 * - Entrances carry subtle travel distance; exits shrink travel and never overshoot.
 * - Spring overshoot is reserved strictly for playful entrances (badges, success checks).
 */
object MediaProMotionDuration {
    /** Snappy exits, icon swaps, and micro-feedback (~62% of [BaseMs]). */
    const val QuickMs: Int = 150

    /** Standard UI opens, docked panels, and banner reveals. */
    const val BaseMs: Int = 240

    /** Screen/route navigation entrances. */
    const val ScreenMs: Int = 300

    /** Screen/route navigation exits (asymmetric faster dismissal). */
    const val ScreenExitMs: Int = 190

    /** Horizontal micro-shake duration for inline validation errors (3 damped cycles). */
    const val ShakeMs: Int = 280
}

object MediaProMotionDistance {
    /** Subtle travel for popovers, cards, and banners. */
    val SubtleDp: Dp = 6.dp

    /** Panel/drawer travel distance. */
    val PanelDp: Dp = 20.dp

    /** Peak horizontal amplitude for error validation micro-shake. */
    val ShakeDp: Dp = 4.dp
}

object MediaProMotionScale {
    /** Restrained scale entrance for dialogs, overlays, and cards. */
    const val ModalInitial: Float = 0.96f

    /** Smaller scale delta on exit so dismissing surfaces settle cleanly. */
    const val ModalExit: Float = 0.98f

    /** Crisp icon/badge swap entrance scale. */
    const val IconInitial: Float = 0.85f

    /** Asymmetric icon swap exit scale. */
    const val IconExit: Float = 0.90f
}

object MediaProMotionEasing {
    /** Smooth ease-out curve matching CSS `cubic-bezier(0.22, 1, 0.36, 1)`. */
    val SmoothOut: Easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
}

object MediaProMotionSpecs {
    const val SpringDampingRatio: Float = 0.72f
    const val SpringStiffness: Float = Spring.StiffnessMediumLow

    fun <T> smoothEnter(durationMs: Int = MediaProMotionDuration.BaseMs): FiniteAnimationSpec<T> =
        tween(durationMillis = durationMs, easing = MediaProMotionEasing.SmoothOut)

    fun <T> quickExit(durationMs: Int = MediaProMotionDuration.QuickMs): FiniteAnimationSpec<T> =
        tween(durationMillis = durationMs, easing = MediaProMotionEasing.SmoothOut)

    /** Reserved strictly for playful entrances (success checks, badges); never use on exits. */
    fun <T> springPopIn(): FiniteAnimationSpec<T> =
        spring(dampingRatio = SpringDampingRatio, stiffness = SpringStiffness)
}

object MediaProTransitions {
    val bannerEnter: EnterTransition =
        expandVertically(animationSpec = MediaProMotionSpecs.smoothEnter()) +
            fadeIn(animationSpec = MediaProMotionSpecs.smoothEnter())

    val bannerExit: ExitTransition =
        shrinkVertically(animationSpec = MediaProMotionSpecs.quickExit()) +
            fadeOut(animationSpec = MediaProMotionSpecs.quickExit())

    val panelEnter: EnterTransition =
        slideInVertically(
            animationSpec = MediaProMotionSpecs.smoothEnter(),
            initialOffsetY = { fullHeight -> (fullHeight / 8).coerceAtLeast(1) },
        ) + fadeIn(animationSpec = MediaProMotionSpecs.smoothEnter())

    val panelExit: ExitTransition =
        slideOutVertically(
            animationSpec = MediaProMotionSpecs.quickExit(),
            targetOffsetY = { fullHeight -> (fullHeight / 16).coerceAtLeast(1) },
        ) + fadeOut(animationSpec = MediaProMotionSpecs.quickExit())

    val overlayEnter: EnterTransition =
        fadeIn(animationSpec = MediaProMotionSpecs.smoothEnter()) +
            scaleIn(
                animationSpec = MediaProMotionSpecs.smoothEnter(),
                initialScale = MediaProMotionScale.ModalInitial,
            )

    val overlayExit: ExitTransition =
        fadeOut(animationSpec = MediaProMotionSpecs.quickExit()) +
            scaleOut(
                animationSpec = MediaProMotionSpecs.quickExit(),
                targetScale = MediaProMotionScale.ModalExit,
            )

    /** Forward route enter: subtle 6% horizontal slide + smooth-out fade. */
    val screenEnter: EnterTransition =
        slideInHorizontally(
            animationSpec = tween<IntOffset>(
                durationMillis = MediaProMotionDuration.ScreenMs,
                easing = MediaProMotionEasing.SmoothOut,
            ),
            initialOffsetX = { fullWidth -> (fullWidth * 0.06f).toInt() },
        ) + fadeIn(animationSpec = MediaProMotionSpecs.smoothEnter(MediaProMotionDuration.ScreenMs))

    /** Forward route exit: faster asymmetric fade with reduced travel. */
    val screenExit: ExitTransition =
        slideOutHorizontally(
            animationSpec = tween<IntOffset>(
                durationMillis = MediaProMotionDuration.ScreenExitMs,
                easing = MediaProMotionEasing.SmoothOut,
            ),
            targetOffsetX = { fullWidth -> -(fullWidth * 0.03f).toInt() },
        ) + fadeOut(animationSpec = MediaProMotionSpecs.quickExit(MediaProMotionDuration.ScreenExitMs))

    /** Back-navigation enter: subtle reverse slide + smooth-out fade. */
    val screenPopEnter: EnterTransition =
        slideInHorizontally(
            animationSpec = tween<IntOffset>(
                durationMillis = MediaProMotionDuration.BaseMs,
                easing = MediaProMotionEasing.SmoothOut,
            ),
            initialOffsetX = { fullWidth -> -(fullWidth * 0.04f).toInt() },
        ) + fadeIn(animationSpec = MediaProMotionSpecs.smoothEnter(MediaProMotionDuration.BaseMs))

    /** Back-navigation exit: crisp asymmetric slide-out + quick fade. */
    val screenPopExit: ExitTransition =
        slideOutHorizontally(
            animationSpec = tween<IntOffset>(
                durationMillis = MediaProMotionDuration.ScreenExitMs,
                easing = MediaProMotionEasing.SmoothOut,
            ),
            targetOffsetX = { fullWidth -> (fullWidth * 0.06f).toInt() },
        ) + fadeOut(animationSpec = MediaProMotionSpecs.quickExit(MediaProMotionDuration.ScreenExitMs))

    /** Quick scale + opacity crossfade for toggle icons (e.g., Play/Pause, Mute/Unmute). */
    val iconSwapSpec: ContentTransform
        get() = (
            fadeIn(animationSpec = MediaProMotionSpecs.smoothEnter(MediaProMotionDuration.QuickMs)) +
                scaleIn(
                    animationSpec = MediaProMotionSpecs.smoothEnter(MediaProMotionDuration.QuickMs),
                    initialScale = MediaProMotionScale.IconInitial,
                )
            ) togetherWith (
            fadeOut(animationSpec = MediaProMotionSpecs.quickExit(110)) +
                scaleOut(
                    animationSpec = MediaProMotionSpecs.quickExit(110),
                    targetScale = MediaProMotionScale.IconExit,
                )
            )
}

/**
 * Pure, unit-testable motion math helpers.
 */
object MediaProMotionMath {
    private const val SHAKE_CYCLES = 3f

    /**
     * Damped 3-cycle horizontal shake curve in `[-1f, 1f]` over normalized `progress` in `[0f, 1f]`.
     * Always returns `0f` at endpoints (`<= 0f`, `>= 1f`) or non-finite inputs so UI settles cleanly.
     */
    fun shakeOffsetFraction(progress: Float): Float {
        if (!progress.isFinite() || progress <= 0f || progress >= 1f) return 0f
        val damping = 1f - progress
        return (sin(progress * SHAKE_CYCLES * 2f * PI.toFloat()) * damping)
    }
}

/**
 * Animates a one-shot spring pop-in scale (`0.85f -> 1f`) whenever [triggerKey] enters composition
 * or changes. Use on success checkmarks and confirmation badges; never on exits.
 */
@Composable
fun rememberPopInScale(
    triggerKey: Any? = Unit,
    initialScale: Float = MediaProMotionScale.IconInitial,
): State<Float> {
    val scale = remember(triggerKey) { Animatable(initialScale) }
    LaunchedEffect(triggerKey) {
        scale.snapTo(initialScale)
        scale.animateTo(targetValue = 1f, animationSpec = MediaProMotionSpecs.springPopIn())
    }
    return scale.asState()
}

/**
 * Animates a damped horizontal validation shake (`+-4dp`, 3 cycles over 280ms) whenever
 * [triggerCount] increments above `0`, auto-reverting to `0f` px.
 */
@Composable
fun rememberValidationShakeOffsetPx(
    triggerCount: Int,
    amplitude: Dp = MediaProMotionDistance.ShakeDp,
): State<Float> {
    val progress = remember { Animatable(0f) }
    val amplitudePx = with(LocalDensity.current) { amplitude.toPx() }
    LaunchedEffect(triggerCount) {
        if (triggerCount > 0) {
            progress.snapTo(0f)
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = MediaProMotionDuration.ShakeMs,
                    easing = LinearEasing,
                ),
            )
        }
    }
    return remember(amplitudePx) {
        derivedStateOf { MediaProMotionMath.shakeOffsetFraction(progress.value) * amplitudePx }
    }
}
