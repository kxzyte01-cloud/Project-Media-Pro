package com.projectmediapro.app.editor

import com.projectmediapro.core.model.BrushStrokePoint
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class ModeledInkPoint(
    val x: Float,
    val y: Float,
    val vx: Float,
    val vy: Float,
    val pressure: Float,
)

/**
 * Offline spring-mass ink stroke modeler backed by `mediapro_ink_stroke_jni.cpp` in
 * `libmediapro_whisper.so` (google/ink-stroke-modeler Apache-2.0 physics), with an identical
 * pure-JVM fallback for host unit tests and zero-crash resilience.
 */
object NativeInkStrokeModeler {

    private const val MAX_RAW_POINTS = 4_096
    private const val MAX_OUT_POINTS = 16_384
    private const val VIRTUAL_SCALE = 1000f
    private const val INV_VIRTUAL_SCALE = 1f / VIRTUAL_SCALE
    private const val BASE_SPRING_MASS = 11f / 32400f
    private const val BASE_DRAG = 72f
    private const val MIN_OUTPUT_RATE_HZ = 180f
    private const val MAX_SUBSTEP_DT = 0.010f
    private const val END_OF_STROKE_MAX_ITERS = 20
    private const val STOP_DISTANCE = 0.5f

    private val nativeLibraryLoaded: Boolean = try {
        System.loadLibrary("mediapro_whisper")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    val isUsingNative: Boolean
        get() = nativeLibraryLoaded

    fun modelStroke(rawPoints: List<BrushStrokePoint>, smoothing: Float): List<ModeledInkPoint> {
        if (rawPoints.isEmpty()) return emptyList()
        val safeSmooth = if (smoothing.isFinite()) smoothing.coerceIn(0f, 1f) else 0.65f
        val count = min(rawPoints.size, MAX_RAW_POINTS)

        if (nativeLibraryLoaded) {
            val packed = FloatArray(count * 4)
            var lastTime = 0f
            for (i in 0 until count) {
                val p = rawPoints[i].sanitized()
                val t = max(lastTime, p.timeSec)
                lastTime = t
                val b = i * 4
                packed[b] = p.x
                packed[b + 1] = p.y
                packed[b + 2] = t
                packed[b + 3] = p.pressure
            }
            val nativeOut = nativeModelStroke(packed, count, safeSmooth)
            if (nativeOut != null && nativeOut.size >= 5) {
                val outCount = nativeOut.size / 5
                return List(outCount) { i ->
                    val b = i * 5
                    ModeledInkPoint(
                        x = nativeOut[b],
                        y = nativeOut[b + 1],
                        vx = nativeOut[b + 2],
                        vy = nativeOut[b + 3],
                        pressure = nativeOut[b + 4],
                    )
                }
            }
        }
        return modelStrokeJvm(rawPoints, count, safeSmooth)
    }

    private fun modelStrokeJvm(
        rawPoints: List<BrushStrokePoint>,
        count: Int,
        smoothing: Float,
    ): List<ModeledInkPoint> {
        val massK = BASE_SPRING_MASS * (0.35f + 1.10f * smoothing)
        val invMassK = 1f / max(1e-6f, massK)
        val drag = BASE_DRAG

        val timeout = 0.012f + 0.036f * smoothing
        val speedFloor = 25f + 25f * smoothing
        val speedCeiling = speedFloor + 30f

        class WobbleItem(val x: Float, val y: Float, val t: Float, val dt: Float, val dist: Float)
        val deque = ArrayDeque<WobbleItem>()
        var wPosX = 0.0
        var wPosY = 0.0
        var distSum = 0.0
        var durSum = 0.0

        fun wobbleSmooth(x: Float, y: Float, t: Float, first: Boolean): Pair<Float, Float> {
            if (first || deque.isEmpty()) {
                deque.clear()
                wPosX = 0.0; wPosY = 0.0; distSum = 0.0; durSum = 0.0
                deque.addLast(WobbleItem(x, y, t, 0f, 0f))
                return x to y
            }
            val prev = deque.last()
            val dt = max(0f, t - prev.t)
            val dx = x - prev.x
            val dy = y - prev.y
            val dist = sqrt(dx * dx + dy * dy)
            deque.addLast(WobbleItem(x, y, t, dt, dist))
            wPosX += x.toDouble() * dt.toDouble()
            wPosY += y.toDouble() * dt.toDouble()
            distSum += dist.toDouble()
            durSum += dt.toDouble()
            while (deque.size > 1 && deque.first().t < t - timeout) {
                val front = deque.removeFirst()
                wPosX -= front.x.toDouble() * front.dt.toDouble()
                wPosY -= front.y.toDouble() * front.dt.toDouble()
                distSum -= front.dist.toDouble()
                durSum -= front.dt.toDouble()
            }
            if (durSum <= 1e-6) return x to y
            val avgX = (wPosX / durSum).toFloat()
            val avgY = (wPosY / durSum).toFloat()
            val avgSpeed = (max(0.0, distSum) / durSum).toFloat()
            val alpha = ((avgSpeed - speedFloor) / max(1e-4f, speedCeiling - speedFloor)).coerceIn(0f, 1f)
            return (avgX + (x - avgX) * alpha) to (avgY + (y - avgY) * alpha)
        }

        val p0 = rawPoints[0].sanitized()
        var posX = p0.x * VIRTUAL_SCALE
        var posY = p0.y * VIRTUAL_SCALE
        var velX = 0f
        var velY = 0f
        wobbleSmooth(posX, posY, p0.timeSec, true)

        val out = ArrayList<ModeledInkPoint>(min(count * 3, MAX_OUT_POINTS))
        out.add(ModeledInkPoint(p0.x, p0.y, 0f, 0f, p0.pressure))
        if (count == 1) return out

        var prevAnchorX = posX
        var prevAnchorY = posY
        var prevPressure = p0.pressure
        var prevTime = p0.timeSec

        for (i in 1 until count) {
            if (out.size >= MAX_OUT_POINTS) break
            val cur = rawPoints[i].sanitized()
            val tCur = max(prevTime + 1e-4f, cur.timeSec)
            val (anchorX, anchorY) = wobbleSmooth(cur.x * VIRTUAL_SCALE, cur.y * VIRTUAL_SCALE, tCur, false)
            val dtTotal = min(0.25f, tCur - prevTime)
            val steps = ceil(dtTotal * MIN_OUTPUT_RATE_HZ).toInt().coerceIn(1, 32)
            val subDt = (dtTotal / steps).coerceIn(1e-5f, MAX_SUBSTEP_DT)

            for (step in 1..steps) {
                if (out.size >= MAX_OUT_POINTS) break
                val u = step.toFloat() / steps.toFloat()
                val axTarget = prevAnchorX + (anchorX - prevAnchorX) * u
                val ayTarget = prevAnchorY + (anchorY - prevAnchorY) * u
                val interpP = prevPressure + (cur.pressure - prevPressure) * u

                val ax = (axTarget - posX) * invMassK - drag * velX
                val ay = (ayTarget - posY) * invMassK - drag * velY
                velX += subDt * ax
                velY += subDt * ay
                posX += subDt * velX
                posY += subDt * velY

                out.add(
                    ModeledInkPoint(
                        x = posX * INV_VIRTUAL_SCALE,
                        y = posY * INV_VIRTUAL_SCALE,
                        vx = velX * INV_VIRTUAL_SCALE,
                        vy = velY * INV_VIRTUAL_SCALE,
                        pressure = interpP,
                    ),
                )
            }
            prevAnchorX = anchorX
            prevAnchorY = anchorY
            prevPressure = cur.pressure
            prevTime = tCur
        }

        val last = rawPoints[count - 1].sanitized()
        val endX = last.x * VIRTUAL_SCALE
        val endY = last.y * VIRTUAL_SCALE
        var dt = 1f / MIN_OUTPUT_RATE_HZ
        for (iter in 0 until END_OF_STROKE_MAX_ITERS) {
            if (out.size >= MAX_OUT_POINTS) break
            val safeDt = dt.coerceIn(1e-5f, MAX_SUBSTEP_DT)
            val ax = (endX - posX) * invMassK - drag * velX
            val ay = (endY - posY) * invMassK - drag * velY
            val candVx = velX + safeDt * ax
            val candVy = velY + safeDt * ay
            val candX = posX + safeDt * candVx
            val candY = posY + safeDt * candVy

            val abx = candX - posX
            val aby = candY - posY
            val len2 = abx * abx + aby * aby
            val closestT = if (len2 <= 1e-8f) 1f else ((endX - posX) * abx + (endY - posY) * aby) / len2
            if (closestT < 1f) {
                dt *= 0.5f
                if (dt < 1e-4f) break
                continue
            }
            val stepDist = sqrt(len2)
            val remDx = endX - candX
            val remDy = endY - candY
            val remDist = sqrt(remDx * remDx + remDy * remDy)
            posX = candX; posY = candY; velX = candVx; velY = candVy
            out.add(
                ModeledInkPoint(
                    x = posX * INV_VIRTUAL_SCALE,
                    y = posY * INV_VIRTUAL_SCALE,
                    vx = velX * INV_VIRTUAL_SCALE,
                    vy = velY * INV_VIRTUAL_SCALE,
                    pressure = last.pressure,
                ),
            )
            if (stepDist < STOP_DISTANCE || remDist < STOP_DISTANCE) break
        }
        return out
    }

    @JvmStatic
    private external fun nativeModelStroke(
        rawPacked4: FloatArray,
        pointCount: Int,
        smoothing: Float,
    ): FloatArray?
}
