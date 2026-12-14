package com.projectmediapro.app.playback.effects

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.projectmediapro.core.model.SpeedRampPreset
import java.util.concurrent.Executor
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * Pure-Kotlin timing, resolution-capping, subframe-count, and activation rules for
 * [OpticalFlowGlEffect]. Kept Android-free so every boundary condition is JVM unit-testable.
 */
object OpticalFlowMath {

    const val DEFAULT_TARGET_FPS: Int = 60
    const val MIN_TARGET_FPS: Int = 24
    const val MAX_TARGET_FPS: Int = 120
    const val MAX_SUBFRAMES_CAP: Int = 4

    /** Hard ceiling on input texture dimensions to prevent untrusted GPU allocation bombs. */
    const val MAX_INPUT_DIMENSION: Int = 4096

    /** Default cap on internal flow working size (1080p ~ 25 MB for 3 RGBA8 textures). */
    const val DEFAULT_MAX_WORKING_DIMENSION: Int = 1920

    /** Gaps longer than 500ms indicate clip cuts or seeks; never warp across discontinuities. */
    const val MAX_INTERPOLATABLE_GAP_US: Long = 500_000L

    /** Minimum ratio (delta / targetInterval) before synthesizing intermediate frames. */
    const val INTERPOLATION_TRIGGER_RATIO: Double = 1.5

    fun targetFrameIntervalUs(targetFps: Int): Long {
        val clampedFps = targetFps.coerceIn(MIN_TARGET_FPS, MAX_TARGET_FPS)
        return 1_000_000L / clampedFps.toLong()
    }

    /**
     * Scales `(inputWidth, inputHeight)` down proportionally if its longer edge exceeds
     * `maxWorkingDimension`, keeping the aspect ratio intact so 4K source clips never allocate
     * 100+ MB of internal optical-flow textures when exporting at 1080p/720p on 4 GB RAM devices.
     */
    fun computeWorkingDimensions(
        inputWidth: Int,
        inputHeight: Int,
        maxWorkingDimension: Int = DEFAULT_MAX_WORKING_DIMENSION,
    ): Pair<Int, Int> {
        val safeW = inputWidth.coerceAtLeast(1)
        val safeH = inputHeight.coerceAtLeast(1)
        val cap = maxWorkingDimension.coerceIn(64, MAX_INPUT_DIMENSION)
        val longest = maxOf(safeW, safeH)
        if (longest <= cap) return safeW to safeH
        val scale = cap.toDouble() / longest.toDouble()
        val outW = (safeW * scale).roundToInt().coerceIn(2, cap)
        val outH = (safeH * scale).roundToInt().coerceIn(2, cap)
        return outW to outH
    }

    /**
     * Returns total output steps between `prev` and `curr` (inclusive of `curr`).
     * `1` means emit `curr` directly with no synthetic subframes.
     * `N > 1` means emit `N - 1` optical-flow subframes followed by the real `curr` frame.
     */
    fun computeSubframeCount(
        deltaUs: Long,
        targetFrameIntervalUs: Long,
        maxSubframes: Int = MAX_SUBFRAMES_CAP,
    ): Int {
        if (deltaUs <= 0L || targetFrameIntervalUs <= 0L) return 1
        if (deltaUs > MAX_INTERPOLATABLE_GAP_US) return 1
        val cap = maxSubframes.coerceIn(1, MAX_SUBFRAMES_CAP)
        if (cap <= 1) return 1
        val ratio = deltaUs.toDouble() / targetFrameIntervalUs.toDouble()
        if (!ratio.isFinite() || ratio < INTERPOLATION_TRIGGER_RATIO) return 1
        return round(ratio).toInt().coerceIn(2, cap)
    }

    /**
     * Overflow-safe integer microsecond timestamp for step `step` in `1..totalSteps`.
     * Guarantees `prevPtsUs < pts < currPtsUs` for `1 <= step < totalSteps` when `delta >= totalSteps`,
     * and exact `currPtsUs` when `step >= totalSteps`.
     */
    fun interpolatedPtsUs(
        prevPtsUs: Long,
        currPtsUs: Long,
        step: Int,
        totalSteps: Int,
    ): Long {
        if (totalSteps <= 1 || step >= totalSteps || currPtsUs <= prevPtsUs) return currPtsUs
        val delta = currPtsUs - prevPtsUs
        // Guard against signed 64-bit overflow when prevPtsUs < 0 and currPtsUs is very large.
        if (delta <= 0L) return currPtsUs
        val safeStep = step.coerceIn(1, totalSteps - 1).toLong()
        val steps = totalSteps.toLong()
        val offset = (delta / steps) * safeStep + ((delta % steps) * safeStep) / steps
        return (prevPtsUs + offset).coerceIn(prevPtsUs, currPtsUs)
    }

    fun interpolationAlpha(step: Int, totalSteps: Int): Float {
        if (totalSteps <= 1) return 1f
        return (step.toFloat() / totalSteps.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * Optical flow activates only when the project toggle is enabled, the clip is real video
     * (not a still image), and the clip slows strictly below 1.0x (positive finite speed) or
     * uses a speed ramp preset.
     */
    fun shouldEnableForClip(
        opticalFlowEnabled: Boolean,
        isStillImage: Boolean,
        effectiveSpeed: Float,
        speedRamp: SpeedRampPreset,
    ): Boolean {
        if (!opticalFlowEnabled || isStillImage) return false
        val slowConstant = effectiveSpeed.isFinite() && effectiveSpeed > 0f && effectiveSpeed < 0.99f
        return slowConstant || speedRamp != SpeedRampPreset.NONE
    }
}

/**
 * Real GPU optical-flow frame-interpolation [GlEffect] for `< 1.0x` slow-motion exports.
 *
 * Implements Media3 1.4.1 [GlShaderProgram] directly (not `BaseGlShaderProgram`, which is strictly
 * 1-in -> 1-out) with a backpressure-safe 3-texture state machine (`prevFrame`, `currFrame`,
 * `outFrame`, capped at `maxWorkingDimension` — ~25 MB at 1080p for 4 GB RAM devices) and a
 * GLES 2.0 2-stage coarse-to-fine single-pixel compass search + damped Lucas-Kanade sub-pixel
 * refinement + confidence-weighted occlusion-safe bidirectional warping shader.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class OpticalFlowGlEffect(
    private val targetFps: Int = OpticalFlowMath.DEFAULT_TARGET_FPS,
    private val maxSubframes: Int = OpticalFlowMath.MAX_SUBFRAMES_CAP,
    private val maxWorkingDimension: Int = OpticalFlowMath.DEFAULT_MAX_WORKING_DIMENSION,
) : GlEffect {

    @Throws(VideoFrameProcessingException::class)
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(
            useHdr = useHdr,
            targetFrameIntervalUs = OpticalFlowMath.targetFrameIntervalUs(targetFps),
            maxSubframes = maxSubframes,
            maxWorkingDimension = maxWorkingDimension,
        )

    private class Program(
        private val useHdr: Boolean,
        private val targetFrameIntervalUs: Long,
        private val maxSubframes: Int,
        private val maxWorkingDimension: Int,
    ) : GlShaderProgram {

        private var inputListener: GlShaderProgram.InputListener =
            object : GlShaderProgram.InputListener {}
        private var outputListener: GlShaderProgram.OutputListener =
            object : GlShaderProgram.OutputListener {}
        private var errorListener: GlShaderProgram.ErrorListener =
            GlShaderProgram.ErrorListener {}
        private var errorListenerExecutor: Executor = Executor { it.run() }

        private val copyProgram: GlProgram
        private val flowProgram: GlProgram

        init {
            var createdCopy: GlProgram? = null
            try {
                createdCopy = GlProgram(
                    LiveColorGradeGlEffect.VERTEX_SHADER,
                    COPY_FRAGMENT_SHADER,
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
                val createdFlow = GlProgram(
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
                copyProgram = createdCopy
                flowProgram = createdFlow
            } catch (e: Exception) {
                runCatching { createdCopy?.delete() }
                throw VideoFrameProcessingException.from(e)
            }
        }

        private var prevFrame: GlTextureInfo? = null
        private var currFrame: GlTextureInfo? = null
        private var outFrame: GlTextureInfo? = null
        private var allocatedWidth: Int = 0
        private var allocatedHeight: Int = 0

        private var hasPrevFrame: Boolean = false
        private var prevPtsUs: Long = 0L
        private var currPtsUs: Long = 0L
        private var pendingSubframes: Int = 0
        private var nextSubframeStep: Int = 0
        private var isOutputInFlight: Boolean = false
        private var isEndOfStreamPending: Boolean = false
        private var isReleased: Boolean = false

        private val texelSizeBuf = FloatArray(2)

        override fun setInputListener(inputListener: GlShaderProgram.InputListener) {
            this.inputListener = inputListener
            if (!isReleased && !isOutputInFlight && pendingSubframes == 0) {
                inputListener.onReadyToAcceptInputFrame()
            }
        }

        override fun setOutputListener(outputListener: GlShaderProgram.OutputListener) {
            this.outputListener = outputListener
        }

        override fun setErrorListener(
            executor: Executor,
            errorListener: GlShaderProgram.ErrorListener,
        ) {
            this.errorListenerExecutor = executor
            this.errorListener = errorListener
        }

        override fun queueInputFrame(
            glObjectsProvider: GlObjectsProvider,
            inputTexture: GlTextureInfo,
            presentationTimeUs: Long,
        ) {
            if (isReleased) {
                inputListener.onInputFrameProcessed(inputTexture)
                return
            }
            if (isOutputInFlight || pendingSubframes > 0) {
                inputListener.onInputFrameProcessed(inputTexture)
                dispatchError(
                    IllegalStateException(
                        "OpticalFlowGlEffect received input frame while output frame is still in flight",
                    ),
                )
                return
            }
            if (inputTexture.width <= 0 ||
                inputTexture.height <= 0 ||
                inputTexture.width > OpticalFlowMath.MAX_INPUT_DIMENSION ||
                inputTexture.height > OpticalFlowMath.MAX_INPUT_DIMENSION
            ) {
                inputListener.onInputFrameProcessed(inputTexture)
                dispatchError(
                    IllegalArgumentException(
                        "Unsupported optical flow frame dimensions: ${inputTexture.width}x${inputTexture.height}",
                    ),
                )
                return
            }

            var inputReturned = false
            try {
                val (workW, workH) = OpticalFlowMath.computeWorkingDimensions(
                    inputTexture.width,
                    inputTexture.height,
                    maxWorkingDimension,
                )
                ensureInternalTextures(glObjectsProvider, workW, workH)
                val curr = currFrame ?: return
                copyTexture(inputTexture.texId, curr)
                inputReturned = true
                inputListener.onInputFrameProcessed(inputTexture)

                currPtsUs = presentationTimeUs
                pendingSubframes = if (hasPrevFrame && presentationTimeUs > prevPtsUs) {
                    OpticalFlowMath.computeSubframeCount(
                        deltaUs = presentationTimeUs - prevPtsUs,
                        targetFrameIntervalUs = targetFrameIntervalUs,
                        maxSubframes = maxSubframes,
                    )
                } else {
                    1
                }
                nextSubframeStep = 1
                emitCurrentStep()
            } catch (e: Exception) {
                if (!inputReturned) {
                    runCatching { inputListener.onInputFrameProcessed(inputTexture) }
                }
                resetPendingEmission()
                dispatchError(e)
            }
        }

        override fun releaseOutputFrame(outputTexture: GlTextureInfo) {
            if (isReleased || !isOutputInFlight) return
            isOutputInFlight = false

            if (nextSubframeStep < pendingSubframes) {
                nextSubframeStep += 1
                try {
                    emitCurrentStep()
                } catch (e: Exception) {
                    resetPendingEmission()
                    dispatchError(e)
                }
                return
            }

            // Final real frame for this input was released: swap prev <-> curr without GPU copy.
            val oldPrev = prevFrame
            prevFrame = currFrame
            currFrame = oldPrev
            prevPtsUs = currPtsUs
            hasPrevFrame = true
            pendingSubframes = 0
            nextSubframeStep = 0

            if (isEndOfStreamPending) {
                isEndOfStreamPending = false
                hasPrevFrame = false
                outputListener.onCurrentOutputStreamEnded()
            } else {
                inputListener.onReadyToAcceptInputFrame()
            }
        }

        override fun signalEndOfCurrentInputStream() {
            if (isReleased) return
            if (isOutputInFlight || (pendingSubframes > 0 && nextSubframeStep <= pendingSubframes)) {
                isEndOfStreamPending = true
            } else {
                hasPrevFrame = false
                outputListener.onCurrentOutputStreamEnded()
            }
        }

        override fun flush() {
            if (isReleased) return
            hasPrevFrame = false
            prevPtsUs = 0L
            currPtsUs = 0L
            resetPendingEmission()
            isEndOfStreamPending = false
            inputListener.onFlush()
            inputListener.onReadyToAcceptInputFrame()
        }

        @Throws(VideoFrameProcessingException::class)
        override fun release() {
            if (isReleased) return
            isReleased = true
            var firstError: Exception? = null
            try {
                copyProgram.delete()
            } catch (e: Exception) {
                firstError = e
            }
            try {
                flowProgram.delete()
            } catch (e: Exception) {
                if (firstError == null) firstError = e
            }
            releaseInternalTextures()
            if (firstError != null) {
                throw VideoFrameProcessingException.from(firstError)
            }
        }

        private fun resetPendingEmission() {
            pendingSubframes = 0
            nextSubframeStep = 0
            isOutputInFlight = false
        }

        private fun emitCurrentStep() {
            val out = outFrame ?: return
            val curr = currFrame ?: return
            val prev = prevFrame
            val ptsUs = if (hasPrevFrame && prev != null && pendingSubframes > 1 && nextSubframeStep < pendingSubframes) {
                val alpha = OpticalFlowMath.interpolationAlpha(nextSubframeStep, pendingSubframes)
                renderOpticalFlow(prev = prev, curr = curr, out = out, alpha = alpha)
                OpticalFlowMath.interpolatedPtsUs(prevPtsUs, currPtsUs, nextSubframeStep, pendingSubframes)
            } else {
                copyTexture(curr.texId, out)
                currPtsUs
            }

            isOutputInFlight = true
            outputListener.onOutputFrameAvailable(out, ptsUs)
        }

        private fun ensureInternalTextures(
            glObjectsProvider: GlObjectsProvider,
            width: Int,
            height: Int,
        ) {
            if (prevFrame != null && currFrame != null && outFrame != null &&
                allocatedWidth == width && allocatedHeight == height
            ) {
                return
            }
            releaseInternalTextures()
            hasPrevFrame = false
            prevFrame = allocateTexture(glObjectsProvider, width, height)
            currFrame = allocateTexture(glObjectsProvider, width, height)
            outFrame = allocateTexture(glObjectsProvider, width, height)
            allocatedWidth = width
            allocatedHeight = height
        }

        private fun allocateTexture(
            glObjectsProvider: GlObjectsProvider,
            width: Int,
            height: Int,
        ): GlTextureInfo {
            val texId = GlUtil.createTexture(width, height, useHdr)
            return try {
                glObjectsProvider.createBuffersForTexture(texId, width, height)
            } catch (e: Exception) {
                if (texId > 0) {
                    GLES20.glDeleteTextures(1, intArrayOf(texId), 0)
                }
                throw e
            }
        }

        private fun releaseInternalTextures() {
            deleteTextureInfo(prevFrame)
            deleteTextureInfo(currFrame)
            deleteTextureInfo(outFrame)
            prevFrame = null
            currFrame = null
            outFrame = null
            allocatedWidth = 0
            allocatedHeight = 0
        }

        private fun deleteTextureInfo(info: GlTextureInfo?) {
            if (info == null) return
            if (info.rboId > 0) {
                GLES20.glDeleteRenderbuffers(1, intArrayOf(info.rboId), 0)
            }
            if (info.fboId > 0) {
                GLES20.glDeleteFramebuffers(1, intArrayOf(info.fboId), 0)
            }
            if (info.texId > 0) {
                GLES20.glDeleteTextures(1, intArrayOf(info.texId), 0)
            }
        }

        private fun copyTexture(srcTexId: Int, dst: GlTextureInfo) {
            GlUtil.focusFramebufferUsingCurrentContext(dst.fboId, dst.width, dst.height)
            GlUtil.clearFocusedBuffers()
            copyProgram.use()
            copyProgram.setSamplerTexIdUniform("uTexSampler", srcTexId, 0)
            copyProgram.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        }

        private fun renderOpticalFlow(
            prev: GlTextureInfo,
            curr: GlTextureInfo,
            out: GlTextureInfo,
            alpha: Float,
        ) {
            GlUtil.focusFramebufferUsingCurrentContext(out.fboId, out.width, out.height)
            GlUtil.clearFocusedBuffers()
            texelSizeBuf[0] = 1f / out.width.coerceAtLeast(1).toFloat()
            texelSizeBuf[1] = 1f / out.height.coerceAtLeast(1).toFloat()
            flowProgram.use()
            flowProgram.setSamplerTexIdUniform("uPrevTex", prev.texId, 0)
            flowProgram.setSamplerTexIdUniform("uCurrTex", curr.texId, 1)
            flowProgram.setFloatUniform("uAlpha", alpha.coerceIn(0f, 1f))
            flowProgram.setFloatsUniform("uTexelSize", texelSizeBuf)
            flowProgram.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        }

        private fun dispatchError(error: Exception) {
            val wrapped = VideoFrameProcessingException.from(error)
            errorListenerExecutor.execute { errorListener.onError(wrapped) }
        }
    }

    companion object {
        val COPY_FRAGMENT_UNIFORMS: Set<String> = setOf("uTexSampler")

        const val COPY_FRAGMENT_SHADER: String =
            "precision mediump float;\n" +
                "#ifdef GL_FRAGMENT_PRECISION_HIGH\n" +
                "varying highp vec2 vTexCoord;\n" +
                "#else\n" +
                "varying vec2 vTexCoord;\n" +
                "#endif\n" +
                "uniform sampler2D uTexSampler;\n" +
                "void main() {\n" +
                "  gl_FragColor = texture2D(uTexSampler, vTexCoord);\n" +
                "}\n"

        val FRAGMENT_UNIFORMS: Set<String> = setOf(
            "uPrevTex",
            "uCurrTex",
            "uAlpha",
            "uTexelSize",
        )

        /**
         * GLES 2.0 2-stage coarse-to-fine single-pixel compass search (8 coarse + 4 fine) +
         * damped 1-step Lucas-Kanade sub-pixel refinement + confidence-weighted bidirectional
         * warping (34 taps/pixel total, FP32 `highp` UVs on Mali-G57 to prevent FP16 stair-stepping).
         * Falls back smoothly to linear cross-fade on occlusions or scene cuts.
         */
        const val FRAGMENT_SHADER: String =
            "precision mediump float;\n" +
                "#ifdef GL_FRAGMENT_PRECISION_HIGH\n" +
                "#define HI_FLOAT highp\n" +
                "#else\n" +
                "#define HI_FLOAT mediump\n" +
                "#endif\n" +
                "varying HI_FLOAT vec2 vTexCoord;\n" +
                "uniform sampler2D uPrevTex;\n" +
                "uniform sampler2D uCurrTex;\n" +
                "uniform float uAlpha;\n" +
                "uniform vec2 uTexelSize;\n" +
                "\n" +
                "float luma(vec3 c) {\n" +
                "  return dot(c, vec3(0.299, 0.587, 0.114));\n" +
                "}\n" +
                "\n" +
                "vec2 searchDir(int idx) {\n" +
                "  if (idx == 0) return vec2(1.0, 0.0);\n" +
                "  if (idx == 1) return vec2(-1.0, 0.0);\n" +
                "  if (idx == 2) return vec2(0.0, 1.0);\n" +
                "  if (idx == 3) return vec2(0.0, -1.0);\n" +
                "  if (idx == 4) return vec2(0.7071, 0.7071);\n" +
                "  if (idx == 5) return vec2(-0.7071, 0.7071);\n" +
                "  if (idx == 6) return vec2(0.7071, -0.7071);\n" +
                "  return vec2(-0.7071, -0.7071);\n" +
                "}\n" +
                "\n" +
                "float matchCost(HI_FLOAT vec2 uv, HI_FLOAT vec2 v, float a, HI_FLOAT vec2 halfTexel, HI_FLOAT vec2 maxUv, HI_FLOAT vec2 invTexel) {\n" +
                "  HI_FLOAT vec2 uvP = clamp(uv - v * a, halfTexel, maxUv);\n" +
                "  HI_FLOAT vec2 uvC = clamp(uv + v * (1.0 - a), halfTexel, maxUv);\n" +
                "  float lp = luma(texture2D(uPrevTex, uvP).rgb);\n" +
                "  float lc = luma(texture2D(uCurrTex, uvC).rgb);\n" +
                "  return abs(lp - lc) + 0.0015 * length(v * invTexel);\n" +
                "}\n" +
                "\n" +
                "void main() {\n" +
                "  float a = clamp(uAlpha, 0.0, 1.0);\n" +
                "  HI_FLOAT vec2 one = vec2(1.0);\n" +
                "  HI_FLOAT vec2 minTexel = vec2(0.0001);\n" +
                "  HI_FLOAT vec2 texel = uTexelSize;\n" +
                "  HI_FLOAT vec2 safeTexel = max(texel, minTexel);\n" +
                "  HI_FLOAT vec2 halfTexel = safeTexel * 0.5;\n" +
                "  HI_FLOAT vec2 maxUv = one - halfTexel;\n" +
                "  HI_FLOAT vec2 invTexel = one / safeTexel;\n" +
                "  HI_FLOAT vec2 uv = clamp(vTexCoord, halfTexel, maxUv);\n" +
                "  vec4 basePrev = texture2D(uPrevTex, uv);\n" +
                "  vec4 baseCurr = texture2D(uCurrTex, uv);\n" +
                "  HI_FLOAT vec2 bestFlow = vec2(0.0);\n" +
                "  float bestCost = abs(luma(basePrev.rgb) - luma(baseCurr.rgb));\n" +
                "  HI_FLOAT vec2 coarseStride = safeTexel * 8.0;\n" +
                "  for (int i = 0; i < 8; i++) {\n" +
                "    HI_FLOAT vec2 cand = searchDir(i) * coarseStride;\n" +
                "    float c = matchCost(uv, cand, a, halfTexel, maxUv, invTexel);\n" +
                "    if (c < bestCost) {\n" +
                "      bestCost = c;\n" +
                "      bestFlow = cand;\n" +
                "    }\n" +
                "  }\n" +
                "  HI_FLOAT vec2 coarseFlow = bestFlow;\n" +
                "  HI_FLOAT vec2 fineStride = safeTexel * 2.5;\n" +
                "  for (int j = 0; j < 4; j++) {\n" +
                "    HI_FLOAT vec2 cand = coarseFlow + searchDir(j) * fineStride;\n" +
                "    float c = matchCost(uv, cand, a, halfTexel, maxUv, invTexel);\n" +
                "    if (c < bestCost) {\n" +
                "      bestCost = c;\n" +
                "      bestFlow = cand;\n" +
                "    }\n" +
                "  }\n" +
                "  HI_FLOAT vec2 uvP0 = clamp(uv - bestFlow * a, halfTexel, maxUv);\n" +
                "  HI_FLOAT vec2 uvC0 = clamp(uv + bestFlow * (1.0 - a), halfTexel, maxUv);\n" +
                "  HI_FLOAT vec2 dx = vec2(safeTexel.x, 0.0);\n" +
                "  HI_FLOAT vec2 dy = vec2(0.0, safeTexel.y);\n" +
                "  float gx = luma(texture2D(uCurrTex, clamp(uvC0 + dx, halfTexel, maxUv)).rgb)\n" +
                "           - luma(texture2D(uCurrTex, clamp(uvC0 - dx, halfTexel, maxUv)).rgb);\n" +
                "  float gy = luma(texture2D(uCurrTex, clamp(uvC0 + dy, halfTexel, maxUv)).rgb)\n" +
                "           - luma(texture2D(uCurrTex, clamp(uvC0 - dy, halfTexel, maxUv)).rgb);\n" +
                "  float it = luma(texture2D(uCurrTex, uvC0).rgb) - luma(texture2D(uPrevTex, uvP0).rgb);\n" +
                "  float denom = gx * gx + gy * gy + 0.02;\n" +
                "  HI_FLOAT vec2 lkDelta = clamp((-it / denom) * vec2(gx, gy), vec2(-1.5), vec2(1.5)) * safeTexel;\n" +
                "  HI_FLOAT vec2 flow = bestFlow + lkDelta;\n" +
                "  vec4 cPrev = texture2D(uPrevTex, clamp(uv - flow * a, halfTexel, maxUv));\n" +
                "  vec4 cCurr = texture2D(uCurrTex, clamp(uv + flow * (1.0 - a), halfTexel, maxUv));\n" +
                "  float err = length(cPrev.rgb - cCurr.rgb);\n" +
                "  float conf = 1.0 - smoothstep(0.12, 0.45, err);\n" +
                "  vec4 rawBlend = mix(basePrev, baseCurr, a);\n" +
                "  vec4 warped = mix(cPrev, cCurr, a);\n" +
                "  gl_FragColor = mix(rawBlend, warped, conf);\n" +
                "}\n"
    }
}
