package com.projectmediapro.feature.captions

import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure-JVM 3D camera pose snapshot for kinetic lyric templates.
 *
 * All angular units are degrees; [panX], [panY], [dollyZ], [blurDx], and [blurDy] are in
 * density-scaled canvas pixels (`u = min(w, h) / 360f`).
 */
data class CameraPose3D(
    val panX: Float = 0f,
    val panY: Float = 0f,
    val dollyZ: Float = 0f,
    val pitchX: Float = 0f,
    val yawY: Float = 0f,
    val rollZ: Float = 0f,
    val blurDx: Float = 0f,
    val blurDy: Float = 0f,
    val blurStrength: Float = 0f,
)

/**
 * Allocation-free mutable pose container populated in place on every render frame.
 */
class MutableCameraPose3D {
    var panX: Float = 0f
    var panY: Float = 0f
    var dollyZ: Float = 0f
    var pitchX: Float = 0f
    var yawY: Float = 0f
    var rollZ: Float = 0f
    var blurDx: Float = 0f
    var blurDy: Float = 0f
    var blurStrength: Float = 0f

    fun snapshot(): CameraPose3D = CameraPose3D(
        panX = panX,
        panY = panY,
        dollyZ = dollyZ,
        pitchX = pitchX,
        yawY = yawY,
        rollZ = rollZ,
        blurDx = blurDx,
        blurDy = blurDy,
        blurStrength = blurStrength,
    )
}

/**
 * Deterministic, seek-safe analytical 3D camera physics shared across flagship lyric templates.
 *
 * Uses zero Android framework types so every pacing curve, whip-pan, Z-dolly, and blur vector
 * is directly unit-testable on the JVM. Never reads wall clock time.
 */
object CameraRigMath {
    private const val MAX_DOLLY_Z_U: Float = 130f
    private const val MAX_ROT_DEG: Float = 24f

    fun sample(
        positionMs: Long,
        wordStartMs: Long,
        wordDurationMs: Float,
        wordIndex: Int,
        lineSeed: Long,
        beatGlow: Float,
        playbackSpeed: Float,
        pacingMode: LyricsPacingMode,
        unitPx: Float,
        intensity: Float = 1f,
        focusX: Float = 0f,
        focusY: Float = 0f,
    ): CameraPose3D {
        val out = MutableCameraPose3D()
        evaluateInto(
            out = out,
            positionMs = positionMs,
            wordStartMs = wordStartMs,
            wordDurationMs = wordDurationMs,
            wordIndex = wordIndex,
            lineSeed = lineSeed,
            beatGlow = beatGlow,
            playbackSpeed = playbackSpeed,
            pacingMode = pacingMode,
            unitPx = unitPx,
            intensity = intensity,
            focusX = focusX,
            focusY = focusY,
        )
        return out.snapshot()
    }

    fun evaluateInto(
        out: MutableCameraPose3D,
        positionMs: Long,
        wordStartMs: Long,
        wordDurationMs: Float,
        wordIndex: Int,
        lineSeed: Long,
        beatGlow: Float,
        playbackSpeed: Float,
        pacingMode: LyricsPacingMode,
        unitPx: Float,
        intensity: Float = 1f,
        focusX: Float = 0f,
        focusY: Float = 0f,
    ) {
        val u = if (unitPx.isFinite() && unitPx > 0f) unitPx else 1f
        val gain = if (intensity.isFinite()) intensity.coerceIn(0f, 2f) else 1f
        val sp = SyncMath.speed(playbackSpeed)
        val beat = SyncMath.clamp01(beatGlow)
        val fx = if (focusX.isFinite()) focusX.coerceIn(-1f, 1f) else 0f
        val fy = if (focusY.isFinite()) focusY.coerceIn(-1f, 1f) else 0f
        val safeDur = max(60f, if (wordDurationMs.isFinite()) wordDurationMs else 300f)

        val preRoll = positionMs < wordStartMs
        val elapsedMs = if (preRoll) 0f else max(0f, (positionMs - wordStartMs).toFloat())
        val entryWin = SyncMath.entryMs(safeDur, pacingMode, sp)
        val et = SyncMath.clamp01(elapsedMs / max(1f, entryWin))
        val wp = SyncMath.clamp01(elapsedMs / safeDur)
        val es = SyncMath.effSec(max(0L, positionMs), sp)

        // Deterministic per-word whip direction so consecutive words alternate cleanly
        val seed = lineSeed + wordIndex * 37L
        val dirSign = if ((wordIndex and 1) == 0) 1f else -1f
        val h1 = HashRand.f01(seed + 11L) * 2f - 1f
        val h2 = HashRand.f01(seed + 29L) * 2f - 1f

        // Analytical damped spring settle (0 -> overshoot -> 1); zeroed during pre-roll
        val spring = if (preRoll) 1f else SyncMath.damped(et, pacingMode.overshoot)
        val settleRemaining = if (preRoll) 0f else (1f - spring)
        val whipVel = if (preRoll) 0f else (exp(-5.2f * et) * (1f - SyncMath.smoothstep(et)))

        when (pacingMode) {
            LyricsPacingMode.MELODIC -> {
                // Lush slow gimbal breathing + gentle continuous forward Z-dolly
                val breathX = sin(es * 0.72f + h1 * 3.14f) * 7.5f * u
                val breathY = cos(es * 0.54f + h2 * 3.14f) * 5.0f * u
                val dolly = (-18f * wp - 10f * beat + 16f * settleRemaining) * u
                val pitch = (cos(es * 0.62f) * 2.4f - fy * 4.5f)
                val yaw = (sin(es * 0.58f) * 3.2f + fx * 5.5f)
                val roll = sin(es * 0.44f + h1) * 1.4f

                out.panX = (breathX - fx * 6f * u) * gain
                out.panY = (breathY - fy * 4f * u) * gain
                out.dollyZ = clampDolly(dolly * gain, u)
                out.pitchX = clampRot(pitch * gain)
                out.yawY = clampRot(yaw * gain)
                out.rollZ = clampRot(roll * gain)
                out.blurDx = (dirSign * 2.2f * u * whipVel) * gain
                out.blurDy = (0.8f * u * whipVel) * gain
                out.blurStrength = SyncMath.clamp01(whipVel * 0.35f * gain)
            }

            LyricsPacingMode.SPEECH -> {
                // Crisp editorial rack-punch toward active word with tight spring settle
                val kickX = dirSign * 14f * u * settleRemaining
                val kickY = (h2 * 6f * u) * settleRemaining
                val dolly = (34f * settleRemaining - 12f * wp - 16f * beat) * u
                val pitch = (-fy * 6.5f + 3.8f * settleRemaining)
                val yaw = (fx * 8.5f + dirSign * 5.5f * settleRemaining)
                val roll = dirSign * 2.8f * settleRemaining + sin(es * 0.9f) * 0.6f

                out.panX = (kickX - fx * 9f * u) * gain
                out.panY = (kickY - fy * 6f * u) * gain
                out.dollyZ = clampDolly(dolly * gain, u)
                out.pitchX = clampRot(pitch * gain)
                out.yawY = clampRot(yaw * gain)
                out.rollZ = clampRot(roll * gain)
                out.blurDx = (dirSign * 7.5f * u * whipVel) * gain
                out.blurDy = (h2 * 2.8f * u * whipVel) * gain
                out.blurStrength = SyncMath.clamp01(whipVel * 0.68f * gain)
            }

            LyricsPacingMode.FAST -> {
                // High-energy whip-pan + Dutch roll + Z-slam with directional shutter smear
                val whipX = dirSign * 30f * u * settleRemaining
                val whipY = (if ((wordIndex % 3) == 0) -14f else 10f) * u * settleRemaining
                val microShakeX = 2.6f * u * beat * sin(es * 43f)
                val microShakeY = 2.2f * u * beat * cos(es * 37f)
                val dolly = (62f * settleRemaining - 22f * wp - 28f * beat) * u
                val pitch = (-fy * 8.0f + dirSign * 6.5f * settleRemaining)
                val yaw = (fx * 11.0f + dirSign * 12.5f * settleRemaining)
                val roll = dirSign * (6.8f * settleRemaining + 1.8f * beat)

                out.panX = (whipX + microShakeX - fx * 11f * u) * gain
                out.panY = (whipY + microShakeY - fy * 8f * u) * gain
                out.dollyZ = clampDolly(dolly * gain, u)
                out.pitchX = clampRot(pitch * gain)
                out.yawY = clampRot(yaw * gain)
                out.rollZ = clampRot(roll * gain)
                out.blurDx = (dirSign * 15f * u * whipVel) * gain
                out.blurDy = ((if ((wordIndex % 3) == 0) -6f else 4.5f) * u * whipVel) * gain
                out.blurStrength = SyncMath.clamp01(max(whipVel, beat * 0.45f) * 0.95f * gain)
            }
        }
    }

    private fun clampDolly(zPx: Float, u: Float): Float {
        val lim = MAX_DOLLY_Z_U * u
        return if (zPx.isFinite()) zPx.coerceIn(-lim, lim) else 0f
    }

    private fun clampRot(deg: Float): Float =
        if (deg.isFinite()) deg.coerceIn(-MAX_ROT_DEG, MAX_ROT_DEG) else 0f
}

/**
 * Zero-allocation `android.graphics.Camera` + `Matrix` 3D perspective projector and
 * directional shutter motion-blur echo helper for Canvas lyric templates.
 */
class KineticCamera3D {
    private val camera = Camera()
    private val matrix = Matrix()

    /**
     * Concatenates the 3D perspective camera transform around the viewport center onto [canvas].
     *
     * Call inside `canvas.save()` / `canvas.restore()`. Use [depthScale] to create real
     * multi-layer parallax (`< 1f` for background layers, `1f` for hero text, `> 1f` for foreground).
     */
    fun applyToCanvas(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        pose: MutableCameraPose3D,
        depthScale: Float = 1f,
    ) {
        if (widthPx <= 0 || heightPx <= 0) return
        val d = if (depthScale.isFinite()) depthScale.coerceIn(0f, 2f) else 1f
        if (d <= 0.001f) return

        val cx = widthPx * 0.5f
        val cy = heightPx * 0.5f
        // Safe perspective eye distance proportional to longest edge (avoids near-plane inversion on 21:9/4K)
        val eyeZ = -max(14f, max(widthPx, heightPx) / 72f)

        val panX = if (pose.panX.isFinite()) pose.panX * d else 0f
        val panY = if (pose.panY.isFinite()) pose.panY * d else 0f
        val maxSafeZ = abs(eyeZ) * 72f * 0.30f
        val safeZ = if (pose.dollyZ.isFinite()) (pose.dollyZ * d).coerceIn(-maxSafeZ, maxSafeZ) else 0f
        val rx = if (pose.pitchX.isFinite()) (pose.pitchX * d).coerceIn(-24f, 24f) else 0f
        val ry = if (pose.yawY.isFinite()) (pose.yawY * d).coerceIn(-24f, 24f) else 0f
        val rz = if (pose.rollZ.isFinite()) (pose.rollZ * d).coerceIn(-24f, 24f) else 0f

        camera.save()
        camera.setLocation(0f, 0f, eyeZ)
        // android.graphics.Camera uses Y-up while Canvas uses Y-down -> negate panY
        camera.translate(panX, -panY, safeZ)
        camera.rotateX(rx)
        camera.rotateY(ry)
        camera.rotateZ(rz)
        camera.getMatrix(matrix)
        camera.restore()

        matrix.preTranslate(-cx, -cy)
        matrix.postTranslate(cx, cy)
        canvas.concat(matrix)
    }

    /**
     * Draws [text] with 1-2 fast directional shutter motion-blur ghost stamps when [pose.blurStrength]
     * is active, preserving [paint]'s original alpha and color.
     */
    fun drawWithMotionEcho(
        canvas: Canvas,
        paint: Paint,
        text: String,
        x: Float,
        y: Float,
        pose: MutableCameraPose3D,
        maxEchoes: Int = 2,
        rotatedCcw90: Boolean = false,
        drawPrimary: Boolean = true,
    ) {
        val strength = pose.blurStrength
        val baseAlpha = Color.alpha(paint.color)
        val dx = if (rotatedCcw90) -pose.blurDy else pose.blurDx
        val dy = if (rotatedCcw90) pose.blurDx else pose.blurDy
        if (strength > 0.08f && maxEchoes > 0 && baseAlpha > 4 &&
            (abs(dx) > 0.4f || abs(dy) > 0.4f)
        ) {
            val origColor = paint.color
            val steps = min(2, maxEchoes)
            for (s in steps downTo 1) {
                val frac = s.toFloat() / steps.toFloat()
                val echoAlpha = (baseAlpha * strength * (if (s == 1) 0.28f else 0.13f)).toInt().coerceIn(0, 255)
                if (echoAlpha > 2) {
                    paint.color = (origColor and 0x00FFFFFF) or (echoAlpha shl 24)
                    canvas.drawText(text, x - dx * frac, y - dy * frac, paint)
                }
            }
            paint.color = origColor
        }
        if (drawPrimary) {
            canvas.drawText(text, x, y, paint)
        }
    }
}
