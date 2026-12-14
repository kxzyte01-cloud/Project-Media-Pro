package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shading and material parameters for [ScultaMesh3DRenderer].
 * Animated fields are mutable so callers can reuse a single instance per template with zero
 * per-frame heap allocations.
 */
internal data class ScultaMaterialStyle(
    val baseArgb: Int,
    val accentArgb: Int,
    val metallic: Float = 0.6f,
    val roughness: Float = 0.3f,
    val edgeAlpha: Float = 0.16f,
    var rimIntensity: Float = 0.35f,
    var overallAlpha: Float = 1f,
    var lightYawRad: Float = 0.55f,
    var lightPitchRad: Float = 0.65f,
)

/**
 * Pure-Kotlin 3D transform, perspective projection, Blinn-Phong lighting, and depth-sort math
 * decoupled from Android [Canvas] so every invariant is unit-tested on the JVM.
 */
internal object ScultaMesh3DMath {

    const val MIN_CAMERA_Z: Float = 1.6f
    const val NEAR_PLANE_Z: Float = 0.2f

    /**
     * Rotates local point `(x, y, z)` in order `Rx(pitch) * Ry(yaw) * Rz(roll)` so [rollRad]
     * spins discs/gears around their native local Z spindle before [yawRad]/[pitchRad] tilt them
     * toward the viewer. Writes `(rx, ry, rz)` into [out] starting at [outOffset].
     */
    fun rotatePoint(
        x: Float,
        y: Float,
        z: Float,
        sinRoll: Float,
        cosRoll: Float,
        sinYaw: Float,
        cosYaw: Float,
        sinPitch: Float,
        cosPitch: Float,
        out: FloatArray,
        outOffset: Int,
    ) {
        // 1. Roll around local Z (spindle spin)
        val x1 = x * cosRoll - y * sinRoll
        val y1 = x * sinRoll + y * cosRoll
        val z1 = z
        // 2. Yaw around Y
        val x2 = x1 * cosYaw + z1 * sinYaw
        val y2 = y1
        val z2 = -x1 * sinYaw + z1 * cosYaw
        // 3. Pitch around X
        val x3 = x2
        val y3 = y2 * cosPitch - z2 * sinPitch
        val z3 = y2 * sinPitch + z2 * cosPitch
        out[outOffset] = x3
        out[outOffset + 1] = y3
        out[outOffset + 2] = z3
    }

    /**
     * Computes signed volume of a closed triangulated mesh. Outward-CCW Sculta meshes have
     * strictly positive signed volume.
     */
    fun signedVolume(mesh: ScultaMesh): Double {
        val v = mesh.vertices
        val t = mesh.triangles
        var sum = 0.0
        var ti = 0
        val limit = mesh.triangleCount * 3
        while (ti < limit) {
            val i0 = t[ti] * 3
            val i1 = t[ti + 1] * 3
            val i2 = t[ti + 2] * 3
            val x0 = v[i0].toDouble()
            val y0 = v[i0 + 1].toDouble()
            val z0 = v[i0 + 2].toDouble()
            val x1 = v[i1].toDouble()
            val y1 = v[i1 + 1].toDouble()
            val z1 = v[i1 + 2].toDouble()
            val x2 = v[i2].toDouble()
            val y2 = v[i2 + 1].toDouble()
            val z2 = v[i2 + 2].toDouble()
            sum += x0 * (y1 * z2 - z1 * y2) +
                y0 * (z1 * x2 - x1 * z2) +
                z0 * (x1 * y2 - y1 * x2)
            ti += 3
        }
        return sum / 6.0
    }

    /**
     * Computes Blinn-Phong + rim shaded ARGB for a front-facing triangle with unit normal `(nx, ny, nz)`
     * and unit view vector `(vx, vy, vz)` pointing from the face center to the camera.
     */
    fun shadeTriangleArgb(
        nx: Float,
        ny: Float,
        nz: Float,
        vx: Float,
        vy: Float,
        vz: Float,
        lx: Float,
        ly: Float,
        lz: Float,
        material: ScultaMaterialStyle,
    ): Int {
        val metallic = SyncMath.clamp01(material.metallic)
        val roughness = if (material.roughness.isFinite()) material.roughness.coerceIn(0.08f, 0.95f) else 0.3f
        val alpha = SyncMath.clamp01(material.overallAlpha)

        // Key light diffuse + cool opposite fill bounce
        val ndotlKey = max(0f, nx * lx + ny * ly + nz * lz)
        val ndotlFill = max(0f, -nx * 0.55f - ny * 0.35f + nz * 0.75f)
        val diffuse = (0.20f + 0.68f * ndotlKey + 0.22f * ndotlFill).coerceIn(0f, 1.15f)

        // Blinn-Phong specular highlight
        val hx = lx + vx
        val hy = ly + vy
        val hz = lz + vz
        val hLen = sqrt(hx * hx + hy * hy + hz * hz)
        val ndoth = if (hLen > 1e-5f) max(0f, (nx * hx + ny * hy + nz * hz) / hLen) else 0f
        val shininess = 8f + (1f - roughness) * 48f
        // Branchless Schlick specular approximation (avoids per-triangle StrictMath.pow overhead)
        val spec = (ndoth / (shininess - shininess * ndoth + ndoth + 1e-6f)) * (0.24f + 0.76f * metallic)

        // Grazing Fresnel rim highlight
        val ndotv = SyncMath.clamp01(nx * vx + ny * vy + nz * vz)
        val rimOneMinus = 1f - ndotv
        val rim = rimOneMinus * rimOneMinus * SyncMath.clamp01(material.rimIntensity)

        val baseR = ((material.baseArgb ushr 16) and 0xFF) / 255f
        val baseG = ((material.baseArgb ushr 8) and 0xFF) / 255f
        val baseB = (material.baseArgb and 0xFF) / 255f

        val accR = ((material.accentArgb ushr 16) and 0xFF) / 255f
        val accG = ((material.accentArgb ushr 8) and 0xFF) / 255f
        val accB = (material.accentArgb and 0xFF) / 255f

        // Metals tint specular reflections toward base/accent; dielectrics reflect neutral white
        val specR = SyncMath.lerp(1f, (baseR * 0.65f + accR * 0.35f), metallic * 0.75f)
        val specG = SyncMath.lerp(1f, (baseG * 0.65f + accG * 0.35f), metallic * 0.75f)
        val specB = SyncMath.lerp(1f, (baseB * 0.65f + accB * 0.35f), metallic * 0.75f)

        val r = (baseR * diffuse + specR * spec + accR * rim).coerceIn(0f, 1f)
        val g = (baseG * diffuse + specG * spec + accG * rim).coerceIn(0f, 1f)
        val b = (baseB * diffuse + specB * spec + accB * rim).coerceIn(0f, 1f)

        val aInt = (alpha * 255f + 0.5f).toInt().coerceIn(0, 255)
        val rInt = (r * 255f + 0.5f).toInt().coerceIn(0, 255)
        val gInt = (g * 255f + 0.5f).toInt().coerceIn(0, 255)
        val bInt = (b * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (aInt shl 24) or (rInt shl 16) or (gInt shl 8) or bInt
    }

    /**
     * In-place insertion sort of [count] visible triangle indices by ascending view-space Z
     * (farthest back first for Painter's algorithm). Zero allocations.
     */
    fun sortBackToFront(indices: IntArray, depths: FloatArray, count: Int) {
        var i = 1
        while (i < count) {
            val keyIdx = indices[i]
            val keyDepth = depths[i]
            var j = i - 1
            while (j >= 0 && depths[j] > keyDepth) {
                indices[j + 1] = indices[j]
                depths[j + 1] = depths[j]
                j--
            }
            indices[j + 1] = keyIdx
            depths[j + 1] = keyDepth
            i++
        }
    }

    fun sanitizeAngle(rad: Float): Float = if (rad.isFinite()) rad else 0f
}

/**
 * Zero-allocation steady-state 3D software renderer for [ScultaMesh] on [android.graphics.Canvas].
 * Renders identically across live Compose preview, style picker thumbnails, and Media3 MP4 export
 * with zero EGL context overhead on 4 GB RAM devices.
 *
 * Threading: not thread-safe; own one instance per template (guarded by `CaptionCanvasRenderer.drawLock`).
 */
internal class ScultaMesh3DRenderer {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val triPath = Path()

    // Scratch buffers grown only when a larger mesh is drawn (never reallocated on steady-state frames)
    private var worldVerts = FloatArray(0)
    private var projX = FloatArray(0)
    private var projY = FloatArray(0)
    private var visibleTris = IntArray(0)
    private var visibleDepths = FloatArray(0)
    private var visibleColors = IntArray(0)

    private fun ensureCapacity(vertexCount: Int, triangleCount: Int) {
        if (worldVerts.size < vertexCount * 3) {
            worldVerts = FloatArray(vertexCount * 3)
            projX = FloatArray(vertexCount)
            projY = FloatArray(vertexCount)
        }
        if (visibleTris.size < triangleCount) {
            visibleTris = IntArray(triangleCount)
            visibleDepths = FloatArray(triangleCount)
            visibleColors = IntArray(triangleCount)
        }
    }

    /**
     * Projects and rasterizes [mesh] centered at `(cx, cy)` onto [canvas].
     * Returns the number of visible triangles drawn.
     */
    fun drawMesh(
        canvas: Canvas,
        mesh: ScultaMesh,
        cx: Float,
        cy: Float,
        scalePx: Float,
        yawRad: Float,
        pitchRad: Float,
        rollRad: Float,
        material: ScultaMaterialStyle,
        cameraZ: Float = 4.2f,
        edgeStrokePx: Float = 0.85f,
    ): Int {
        if (mesh.vertexCount < 3 || mesh.triangleCount < 1) return 0
        if (!cx.isFinite() || !cy.isFinite() || !scalePx.isFinite() || scalePx <= 1f) return 0
        if (!material.overallAlpha.isFinite() || material.overallAlpha <= 0.004f) return 0

        val camZ = if (cameraZ.isFinite()) max(ScultaMesh3DMath.MIN_CAMERA_Z, cameraZ) else 4.2f
        val yaw = ScultaMesh3DMath.sanitizeAngle(yawRad)
        val pitch = ScultaMesh3DMath.sanitizeAngle(pitchRad)
        val roll = ScultaMesh3DMath.sanitizeAngle(rollRad)

        ensureCapacity(mesh.vertexCount, mesh.triangleCount)

        val sinR = sin(roll)
        val cosR = cos(roll)
        val sinY = sin(yaw)
        val cosY = cos(yaw)
        val sinP = sin(pitch)
        val cosP = cos(pitch)

        // 1. Transform and perspective-project all vertices once
        val srcV = mesh.vertices
        val wV = worldVerts
        val pX = projX
        val pY = projY
        val vCount = mesh.vertexCount
        for (i in 0 until vCount) {
            val o = i * 3
            ScultaMesh3DMath.rotatePoint(
                x = srcV[o],
                y = srcV[o + 1],
                z = srcV[o + 2],
                sinRoll = sinR,
                cosRoll = cosR,
                sinYaw = sinY,
                cosYaw = cosY,
                sinPitch = sinP,
                cosPitch = cosP,
                out = wV,
                outOffset = o,
            )
            val dz = camZ - wV[o + 2]
            if (dz > ScultaMesh3DMath.NEAR_PLANE_Z) {
                val persp = (scalePx * camZ) / dz
                pX[i] = cx + wV[o] * persp
                pY[i] = cy - wV[o + 1] * persp
            } else {
                pX[i] = Float.NaN
                pY[i] = Float.NaN
            }
        }

        // Key light direction (normalized)
        val lYaw = ScultaMesh3DMath.sanitizeAngle(material.lightYawRad)
        val lPitch = ScultaMesh3DMath.sanitizeAngle(material.lightPitchRad)
        val cosLP = cos(lPitch)
        val lx = sin(lYaw) * cosLP
        val ly = sin(lPitch)
        val lz = cos(lYaw) * cosLP

        // 2. Backface cull + shade visible triangles
        val tris = mesh.triangles
        val tCount = mesh.triangleCount
        var visCount = 0
        for (t in 0 until tCount) {
            val ti = t * 3
            val i0 = tris[ti]
            val i1 = tris[ti + 1]
            val i2 = tris[ti + 2]
            if (pX[i0].isNaN() || pX[i1].isNaN() || pX[i2].isNaN()) continue

            val o0 = i0 * 3
            val o1 = i1 * 3
            val o2 = i2 * 3

            val x0 = wV[o0]
            val y0 = wV[o0 + 1]
            val z0 = wV[o0 + 2]
            val e1x = wV[o1] - x0
            val e1y = wV[o1 + 1] - y0
            val e1z = wV[o1 + 2] - z0
            val e2x = wV[o2] - x0
            val e2y = wV[o2 + 1] - y0
            val e2z = wV[o2 + 2] - z0

            // Outward normal n = e1 x e2
            var nx = e1y * e2z - e1z * e2y
            var ny = e1z * e2x - e1x * e2z
            var nz = e1x * e2y - e1y * e2x
            val nLen = sqrt(nx * nx + ny * ny + nz * nz)
            if (nLen <= 1e-6f) continue
            val invN = 1f / nLen
            nx *= invN
            ny *= invN
            nz *= invN

            // View vector from triangle centroid to camera (0, 0, camZ)
            val mcx = (x0 + wV[o1] + wV[o2]) * (1f / 3f)
            val mcy = (y0 + wV[o1 + 1] + wV[o2 + 1]) * (1f / 3f)
            val mcz = (z0 + wV[o1 + 2] + wV[o2 + 2]) * (1f / 3f)
            var vx = -mcx
            var vy = -mcy
            var vz = camZ - mcz
            val vLen = sqrt(vx * vx + vy * vy + vz * vz)
            if (vLen <= 1e-6f) continue
            val invV = 1f / vLen
            vx *= invV
            vy *= invV
            vz *= invV

            // Perspective backface culling
            if (nx * vx + ny * vy + nz * vz <= 0f) continue

            visibleTris[visCount] = t
            visibleDepths[visCount] = mcz
            visibleColors[t] = ScultaMesh3DMath.shadeTriangleArgb(
                nx = nx,
                ny = ny,
                nz = nz,
                vx = vx,
                vy = vy,
                vz = vz,
                lx = lx,
                ly = ly,
                lz = lz,
                material = material,
            )
            visCount++
        }

        if (visCount == 0) return 0

        // 3. Painter's algorithm sort (ascending view-space Z = back-to-front)
        ScultaMesh3DMath.sortBackToFront(visibleTris, visibleDepths, visCount)

        // 4. Rasterize depth-sorted triangles onto Canvas
        val drawEdges = material.edgeAlpha > 0.01f && edgeStrokePx > 0.1f
        if (drawEdges) {
            edgePaint.strokeWidth = edgeStrokePx
            edgePaint.color = alphaOf(
                material.accentArgb,
                SyncMath.clamp01(material.edgeAlpha * material.overallAlpha),
            )
        }

        for (k in 0 until visCount) {
            val t = visibleTris[k]
            val ti = t * 3
            val i0 = tris[ti]
            val i1 = tris[ti + 1]
            val i2 = tris[ti + 2]

            triPath.rewind()
            triPath.moveTo(pX[i0], pY[i0])
            triPath.lineTo(pX[i1], pY[i1])
            triPath.lineTo(pX[i2], pY[i2])
            triPath.close()

            fillPaint.color = visibleColors[t]
            canvas.drawPath(triPath, fillPaint)
            if (drawEdges) {
                canvas.drawPath(triPath, edgePaint)
            }
        }
        return visCount
    }
}
