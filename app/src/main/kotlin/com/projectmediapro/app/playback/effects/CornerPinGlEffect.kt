package com.projectmediapro.app.playback.effects

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.projectmediapro.core.model.CornerPinConfig
import kotlin.math.abs

/** Immutable per-clip GPU 4-point CornerPin snapshot consumed at 60 FPS via @Volatile. */
data class CornerPinParams(
    val enabled: Boolean = false,
    val topLeftX: Float = 0f,
    val topLeftY: Float = 0f,
    val topRightX: Float = 1f,
    val topRightY: Float = 0f,
    val bottomLeftX: Float = 0f,
    val bottomLeftY: Float = 1f,
    val bottomRightX: Float = 1f,
    val bottomRightY: Float = 1f,
    val edgeFeather: Float = CornerPinConfig.DEFAULT_FEATHER,
) {
    val isActive: Boolean
        get() = enabled && !isIdentityCorners

    private val isIdentityCorners: Boolean
        get() = abs(topLeftX) <= 0.001f &&
            abs(topLeftY) <= 0.001f &&
            abs(topRightX - 1f) <= 0.001f &&
            abs(topRightY) <= 0.001f &&
            abs(bottomLeftX) <= 0.001f &&
            abs(bottomLeftY - 1f) <= 0.001f &&
            abs(bottomRightX - 1f) <= 0.001f &&
            abs(bottomRightY - 1f) <= 0.001f

    fun sanitized(): CornerPinParams = CornerPinParams(
        enabled = enabled,
        topLeftX = finiteClamp(topLeftX, 0f, CornerPinConfig.MIN_COORD, CornerPinConfig.MAX_COORD),
        topLeftY = finiteClamp(topLeftY, 0f, CornerPinConfig.MIN_COORD, CornerPinConfig.MAX_COORD),
        topRightX = finiteClamp(topRightX, 1f, CornerPinConfig.MIN_COORD, CornerPinConfig.MAX_COORD),
        topRightY = finiteClamp(topRightY, 0f, CornerPinConfig.MIN_COORD, CornerPinConfig.MAX_COORD),
        bottomLeftX = finiteClamp(bottomLeftX, 0f, CornerPinConfig.MIN_COORD, CornerPinConfig.MAX_COORD),
        bottomLeftY = finiteClamp(bottomLeftY, 1f, CornerPinConfig.MIN_COORD, CornerPinConfig.MAX_COORD),
        bottomRightX = finiteClamp(bottomRightX, 1f, CornerPinConfig.MIN_COORD, CornerPinConfig.MAX_COORD),
        bottomRightY = finiteClamp(bottomRightY, 1f, CornerPinConfig.MIN_COORD, CornerPinConfig.MAX_COORD),
        edgeFeather = finiteClamp(edgeFeather, CornerPinConfig.DEFAULT_FEATHER, 0f, CornerPinConfig.MAX_FEATHER),
    )

    companion object {
        val DISABLED = CornerPinParams()

        fun fromConfig(config: CornerPinConfig?): CornerPinParams {
            if (config == null || !config.enabled) return DISABLED
            val safe = config.sanitized()
            if (safe.isIdentity) return DISABLED
            return CornerPinParams(
                enabled = true,
                topLeftX = safe.topLeftX,
                topLeftY = safe.topLeftY,
                topRightX = safe.topRightX,
                topRightY = safe.topRightY,
                bottomLeftX = safe.bottomLeftX,
                bottomLeftY = safe.bottomLeftY,
                bottomRightX = safe.bottomRightX,
                bottomRightY = safe.bottomRightY,
                edgeFeather = safe.edgeFeather,
            ).sanitized()
        }

        private fun finiteClamp(value: Float, fallback: Float, minV: Float, maxV: Float): Float =
            if (value.isFinite()) value.coerceIn(minV, maxV) else fallback
    }
}

/**
 * Pure Double-precision 3x3 projective inverse-homography solver for 4-Point CornerPin.
 * Maps destination GL bottom-up UV coordinates back to source texture UV [0, 1]^2.
 */
object CornerPinMath {

    private val IDENTITY_3X3 = floatArrayOf(
        1f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 1f,
    )

    /**
     * Returns row-major 3x3 inverse homography [m00, m01, m02, m10, m11, m12, m20, m21, m22]
     * mapping GL destination (x, y, 1) -> source (u, v, w).
     * Falls back to identity if the quad is degenerate, concave, or self-intersecting.
     */
    fun computeInverseHomography(params: CornerPinParams): FloatArray {
        val p = params.sanitized()
        if (!p.isActive) return IDENTITY_3X3.copyOf()

        // Convert UI top-down coordinates (y=0 top, y=1 bottom) to GL bottom-up UV (y=1 top, y=0 bottom).
        val dx0 = p.topLeftX.toDouble()
        val dy0 = 1.0 - p.topLeftY.toDouble()
        val dx1 = p.topRightX.toDouble()
        val dy1 = 1.0 - p.topRightY.toDouble()
        val dx2 = p.bottomLeftX.toDouble()
        val dy2 = 1.0 - p.bottomLeftY.toDouble()
        val dx3 = p.bottomRightX.toDouble()
        val dy3 = 1.0 - p.bottomRightY.toDouble()

        // Guard against concave, twisted, or collapsed quads (clockwise in GL: TL -> TR -> BR -> BL).
        if (!isStrictlyConvexQuad(dx0, dy0, dx1, dy1, dx3, dy3, dx2, dy2)) {
            return IDENTITY_3X3.copyOf()
        }

        val cx = (dx0 + dx1 + dx2 + dx3) * 0.25
        val cy = (dy0 + dy1 + dy2 + dy3) * 0.25
        // Solve in centroid-shifted coordinates so a vanishing line through (0, 0) never makes m22 = 1 singular.
        val destX = doubleArrayOf(dx0 - cx, dx1 - cx, dx2 - cx, dx3 - cx)
        val destY = doubleArrayOf(dy0 - cy, dy1 - cy, dy2 - cy, dy3 - cy)
        val srcU = doubleArrayOf(0.0, 1.0, 0.0, 1.0)
        val srcV = doubleArrayOf(1.0, 1.0, 0.0, 0.0)

        // 8x8 augmented matrix [A | b] for unknowns [m00, m01, m02, m10, m11, m12, m20, m21], with m22' = 1 at centroid.
        val mat = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val x = destX[i]
            val y = destY[i]
            val u = srcU[i]
            val v = srcV[i]

            val rU = i * 2
            mat[rU][0] = x
            mat[rU][1] = y
            mat[rU][2] = 1.0
            mat[rU][6] = -u * x
            mat[rU][7] = -u * y
            mat[rU][8] = u

            val rV = rU + 1
            mat[rV][3] = x
            mat[rV][4] = y
            mat[rV][5] = 1.0
            mat[rV][6] = -v * x
            mat[rV][7] = -v * y
            mat[rV][8] = v
        }

        val sol = solveLinear8x8(mat) ?: return IDENTITY_3X3.copyOf()
        // Compose H = H_shifted * T(-cx, -cy) back to GL UV space; at centroid (cx, cy), w = 1.0 > 0.
        val m00 = sol[0]
        val m01 = sol[1]
        val m02 = sol[2] - m00 * cx - m01 * cy
        val m10 = sol[3]
        val m11 = sol[4]
        val m12 = sol[5] - m10 * cx - m11 * cy
        val m20 = sol[6]
        val m21 = sol[7]
        val m22 = 1.0 - m20 * cx - m21 * cy
        val out = floatArrayOf(
            m00.toFloat(), m01.toFloat(), m02.toFloat(),
            m10.toFloat(), m11.toFloat(), m12.toFloat(),
            m20.toFloat(), m21.toFloat(), m22.toFloat(),
        )
        if (out.any { !it.isFinite() }) return IDENTITY_3X3.copyOf()
        return out
    }

    /** Evaluates the inverse homography at GL coordinate (x, y) -> Pair(u, v) or null if behind horizon. */
    fun mapDestToSource(invH: FloatArray, glX: Float, glY: Float): Pair<Float, Float>? {
        if (invH.size < 9) return null
        val w = invH[6] * glX + invH[7] * glY + invH[8]
        if (!w.isFinite() || w <= 0.0001f) return null
        val u = (invH[0] * glX + invH[1] * glY + invH[2]) / w
        val v = (invH[3] * glX + invH[4] * glY + invH[5]) / w
        return u to v
    }

    /** Returns true when the 4 UI top-down corners form a strictly convex, non-twisted quad. */
    fun isConvexQuad(
        topLeftX: Float, topLeftY: Float,
        topRightX: Float, topRightY: Float,
        bottomLeftX: Float, bottomLeftY: Float,
        bottomRightX: Float, bottomRightY: Float,
    ): Boolean = isStrictlyConvexQuad(
        topLeftX.toDouble(), 1.0 - topLeftY.toDouble(),
        topRightX.toDouble(), 1.0 - topRightY.toDouble(),
        bottomRightX.toDouble(), 1.0 - bottomRightY.toDouble(),
        bottomLeftX.toDouble(), 1.0 - bottomLeftY.toDouble(),
    )

    private fun isStrictlyConvexQuad(
        x0: Double, y0: Double,
        x1: Double, y1: Double,
        x2: Double, y2: Double,
        x3: Double, y3: Double,
    ): Boolean {
        val xs = doubleArrayOf(x0, x1, x2, x3)
        val ys = doubleArrayOf(y0, y1, y2, y3)
        var sign = 0
        for (i in 0 until 4) {
            val a = i
            val b = (i + 1) % 4
            val c = (i + 2) % 4
            val cross = (xs[b] - xs[a]) * (ys[c] - ys[b]) - (ys[b] - ys[a]) * (xs[c] - xs[b])
            if (abs(cross) < 1e-4) return false
            val s = if (cross > 0.0) 1 else -1
            if (sign == 0) {
                sign = s
            } else if (sign != s) {
                return false
            }
        }
        return true
    }

    private fun solveLinear8x8(a: Array<DoubleArray>): DoubleArray? {
        val n = 8
        for (col in 0 until n) {
            var pivotRow = col
            var maxAbs = abs(a[col][col])
            for (row in col + 1 until n) {
                val candidate = abs(a[row][col])
                if (candidate > maxAbs) {
                    maxAbs = candidate
                    pivotRow = row
                }
            }
            if (maxAbs < 1e-9) return null
            if (pivotRow != col) {
                val tmp = a[col]
                a[col] = a[pivotRow]
                a[pivotRow] = tmp
            }
            val pivot = a[col][col]
            for (row in col + 1 until n) {
                val factor = a[row][col] / pivot
                if (factor != 0.0) {
                    for (k in col until n + 1) {
                        a[row][k] -= factor * a[col][k]
                    }
                }
            }
        }
        val x = DoubleArray(n)
        for (row in n - 1 downTo 0) {
            var sum = a[row][n]
            for (k in row + 1 until n) {
                sum -= a[row][k] * x[k]
            }
            val diag = a[row][row]
            if (abs(diag) < 1e-9) return null
            x[row] = sum / diag
        }
        return x
    }
}

/**
 * Single-pass GLES 2.0 4-Point CornerPin perspective warp shader (Natron/OpenFX-Misc-inspired).
 * Uses a CPU-solved Double-precision 3x3 inverse homography passed as 3 vec3 row uniforms
 * (zero loops, zero matrix-API drift, strict GLES 2.0 compatibility, premultiplied AA border).
 */
@androidx.annotation.OptIn(UnstableApi::class)
class CornerPinGlEffect(
    initial: CornerPinParams = CornerPinParams.DISABLED,
    private val paramsProvider: ((Long) -> CornerPinParams)? = null,
) : GlEffect {

    @Volatile
    private var params: CornerPinParams = initial.sanitized()

    fun update(newParams: CornerPinParams) {
        params = newParams.sanitized()
    }

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(useHdr)

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false

    private inner class Program(useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {

        private val glProgram: GlProgram = GlProgram(
            LiveColorGradeGlEffect.VERTEX_SHADER,
            FRAGMENT_SHADER,
        ).apply {
            setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
            setBufferAttribute(
                "aTexCoords",
                LiveColorGradeGlEffect.TEXTURE_COORDS,
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
        }

        private var cachedParams: CornerPinParams? = null
        private var cachedInvH: FloatArray = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

        override fun configure(inputWidth: Int, inputHeight: Int): Size =
            Size(inputWidth, inputHeight)

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                val p = (paramsProvider?.invoke(presentationTimeUs) ?: params).sanitized()
                if (p != cachedParams) {
                    cachedInvH = CornerPinMath.computeInverseHomography(p)
                    cachedParams = p
                }
                val h = cachedInvH
                glProgram.use()
                glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                glProgram.setFloatUniform("uEnabled", if (p.isActive) 1f else 0f)
                glProgram.setFloatsUniform("uInvRow0", floatArrayOf(h[0], h[1], h[2]))
                glProgram.setFloatsUniform("uInvRow1", floatArrayOf(h[3], h[4], h[5]))
                glProgram.setFloatsUniform("uInvRow2", floatArrayOf(h[6], h[7], h[8]))
                glProgram.setFloatUniform("uEdgeFeather", p.edgeFeather)
                glProgram.bindAttributesAndUniforms()
                GlUtil.clearFocusedBuffers()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e, presentationTimeUs)
            }
        }

        override fun release() {
            glProgram.delete()
            super.release()
        }
    }

    companion object {
        const val FRAGMENT_SHADER: String =
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\n" +
                "precision highp float;\n" +
                "#else\n" +
                "precision mediump float;\n" +
                "#endif\n" +
                "varying vec2 vTexCoord;\n" +
                "uniform sampler2D uTexSampler;\n" +
                "uniform float uEnabled;\n" +
                "uniform vec3 uInvRow0;\n" +
                "uniform vec3 uInvRow1;\n" +
                "uniform vec3 uInvRow2;\n" +
                "uniform float uEdgeFeather;\n" +
                "void main() {\n" +
                "  if (uEnabled < 0.5) {\n" +
                "    gl_FragColor = texture2D(uTexSampler, vTexCoord);\n" +
                "    return;\n" +
                "  }\n" +
                "  vec3 p = vec3(vTexCoord, 1.0);\n" +
                "  float w = dot(uInvRow2, p);\n" +
                "  if (w <= 0.0001) {\n" +
                "    gl_FragColor = vec4(0.0, 0.0, 0.0, 0.0);\n" +
                "    return;\n" +
                "  }\n" +
                "  vec2 srcUv = vec2(dot(uInvRow0, p), dot(uInvRow1, p)) / w;\n" +
                "  float f = max(uEdgeFeather, 0.001);\n" +
                "  float mx = smoothstep(0.0, f, srcUv.x) * smoothstep(0.0, f, 1.0 - srcUv.x);\n" +
                "  float my = smoothstep(0.0, f, srcUv.y) * smoothstep(0.0, f, 1.0 - srcUv.y);\n" +
                "  float mask = mx * my;\n" +
                "  if (mask <= 0.0001) {\n" +
                "    gl_FragColor = vec4(0.0, 0.0, 0.0, 0.0);\n" +
                "    return;\n" +
                "  }\n" +
                "  vec4 tex = texture2D(uTexSampler, clamp(srcUv, 0.0005, 0.9995));\n" +
                "  gl_FragColor = vec4(tex.rgb * mask, tex.a * mask);\n" +
                "}\n"

        val FRAGMENT_UNIFORMS: Set<String> = setOf(
            "uTexSampler",
            "uEnabled",
            "uInvRow0",
            "uInvRow1",
            "uInvRow2",
            "uEdgeFeather",
        )
    }
}
