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
import com.projectmediapro.core.model.ClipTransition
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.MotionCurves
import java.util.concurrent.Executor
import kotlin.math.roundToInt

/** Timeline interval metadata for a main-track video clip used to derive Morph Cut windows. */
data class MorphCutClipSpan(
    val clipId: String,
    val startMs: Long,
    val durationMs: Long,
    val visualEffects: ClipVisualEffects?,
)

/** Export-mode junction window in continuous composition microseconds. */
data class MorphCutWindow(
    val junctionKey: String,
    val cutTimeUs: Long,
    val durationUs: Long,
)

enum class MorphCutPhase {
    PASS_THROUGH,
    CAPTURE_OUTGOING,
    MORPH,
}

/** Lock-free frame directive consumed by [MorphCutGlEffect] in both live preview and export. */
data class MorphCutLiveState(
    val phase: MorphCutPhase = MorphCutPhase.PASS_THROUGH,
    val junctionKey: String = "",
    val alpha: Float = 0f,
    val exposureMatch: Boolean = true,
)

/**
 * Pure-Kotlin timing, junction resolution, and audio-seam math for [MorphCutGlEffect].
 * Kept Android-free so every boundary condition is JVM unit-testable.
 */
object MorphCutMath {
    const val MAX_INPUT_DIMENSION: Int = 4096
    const val DEFAULT_MAX_WORKING_DIMENSION: Int = 1920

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


    const val MIN_MORPH_MS: Long = ClipVisualEffects.MIN_MORPH_CUT_MS
    const val DEFAULT_MORPH_MS: Long = ClipVisualEffects.DEFAULT_MORPH_CUT_MS
    const val MAX_MORPH_MS: Long = ClipVisualEffects.MAX_MORPH_CUT_MS

    /** Capture outgoing tail frames within the last 250 ms before a Morph Cut junction. */
    const val CAPTURE_LEAD_US: Long = 250_000L
    const val CAPTURE_LEAD_MS: Long = 250L

    /** Automatic S-curve audio micro-seam applied on each side of a Morph Cut to eliminate clicks. */
    const val AUDIO_SEAM_MS: Long = ClipVisualEffects.MORPH_AUDIO_SEAM_MS

    /**
     * Resolves whether the junction between adjacent clips `prev` (outgoing) and `next` (incoming)
     * is a Morph Cut, returning the sanitized morph duration in milliseconds or `0L` if inactive.
     */
    fun junctionDurationMs(
        prev: MorphCutClipSpan,
        next: MorphCutClipSpan,
    ): Long {
        if (prev.durationMs <= 0L || next.durationMs <= 0L) return 0L
        val prevFx = prev.visualEffects?.sanitized(prev.durationMs)
        val nextFx = next.visualEffects?.sanitized(next.durationMs)
        val nextInMorph = nextFx?.transitionIn == ClipTransition.MORPH_CUT && nextFx.fadeInMs > 0L
        val prevOutMorph = prevFx?.transitionOut == ClipTransition.MORPH_CUT && prevFx.fadeOutMs > 0L
        if (!nextInMorph && !prevOutMorph) return 0L

        val requestedMs = when {
            nextInMorph && prevOutMorph -> maxOf(nextFx?.fadeInMs ?: 0L, prevFx?.fadeOutMs ?: 0L)
            nextInMorph -> nextFx?.fadeInMs ?: 0L
            else -> prevFx?.fadeOutMs ?: 0L
        }
        val maxAllowedMs = minOf(
            MAX_MORPH_MS,
            prev.durationMs / 2L,
            next.durationMs / 2L,
        )
        if (maxAllowedMs <= 0L) return 0L
        val minAllowedMs = minOf(MIN_MORPH_MS, maxAllowedMs)
        return requestedMs.coerceIn(minAllowedMs, maxAllowedMs)
    }

    /** Builds ordered export-mode [MorphCutWindow]s for every active Morph Cut junction. */
    fun buildExportWindows(spans: List<MorphCutClipSpan>): List<MorphCutWindow> {
        if (spans.size < 2) return emptyList()
        val result = ArrayList<MorphCutWindow>()
        for (i in 0 until spans.size - 1) {
            val prev = spans[i]
            val next = spans[i + 1]
            val durMs = junctionDurationMs(prev, next)
            if (durMs <= 0L) continue
            val cutUs = next.startMs.coerceAtLeast(0L) * 1_000L
            result.add(
                MorphCutWindow(
                    junctionKey = junctionKey(prev.clipId, next.clipId),
                    cutTimeUs = cutUs,
                    durationUs = durMs * 1_000L,
                ),
            )
        }
        return result
    }

    /** Evaluates export-mode morph directive strictly from monotonic composition `ptsUs`. */
    fun evaluateExportAt(
        ptsUs: Long,
        windows: List<MorphCutWindow>,
    ): MorphCutLiveState {
        if (windows.isEmpty() || ptsUs < 0L) return MorphCutLiveState()
        // Check active MORPH window first (incoming clip head takes priority if two cuts are close).
        for (i in windows.indices) {
            val w = windows[i]
            if (w.durationUs <= 0L) continue
            val endUs = saturatingAdd(w.cutTimeUs, w.durationUs)
            if (ptsUs >= w.cutTimeUs && ptsUs < endUs) {
                val raw = ((ptsUs - w.cutTimeUs).toFloat() / w.durationUs.toFloat()).coerceIn(0f, 1f)
                return MorphCutLiveState(
                    phase = MorphCutPhase.MORPH,
                    junctionKey = w.junctionKey,
                    alpha = MotionCurves.smoothstep(raw),
                    exposureMatch = true,
                )
            }
        }
        for (i in windows.indices) {
            val w = windows[i]
            val captureStartUs = (w.cutTimeUs - CAPTURE_LEAD_US).coerceAtLeast(0L)
            if (ptsUs >= captureStartUs && ptsUs < w.cutTimeUs) {
                return MorphCutLiveState(
                    phase = MorphCutPhase.CAPTURE_OUTGOING,
                    junctionKey = w.junctionKey,
                    alpha = 0f,
                    exposureMatch = true,
                )
            }
        }
        return MorphCutLiveState()
    }

    /** Evaluates live-preview morph directive for the currently playing segment without allocations. */
    fun evaluateLiveAt(
        segmentIndex: Int,
        posInClipMs: Long,
        spans: List<MorphCutClipSpan>,
    ): MorphCutLiveState {
        if (segmentIndex !in spans.indices || spans.size < 2) return MorphCutLiveState()
        val curr = spans[segmentIndex]
        val clampedPos = posInClipMs.coerceIn(0L, curr.durationMs.coerceAtLeast(0L))

        // Incoming morph at the head of `curr` (from `prev -> curr`)
        if (segmentIndex > 0) {
            val prev = spans[segmentIndex - 1]
            val morphMs = junctionDurationMs(prev, curr)
            if (morphMs > 0L && clampedPos < morphMs) {
                val raw = (clampedPos.toFloat() / morphMs.toFloat()).coerceIn(0f, 1f)
                return MorphCutLiveState(
                    phase = MorphCutPhase.MORPH,
                    junctionKey = junctionKey(prev.clipId, curr.clipId),
                    alpha = MotionCurves.smoothstep(raw),
                    exposureMatch = true,
                )
            }
        }

        // Outgoing capture at the tail of `curr` (preparing for `curr -> next`)
        if (segmentIndex + 1 < spans.size) {
            val next = spans[segmentIndex + 1]
            val morphMs = junctionDurationMs(curr, next)
            if (morphMs > 0L) {
                val captureStartMs = (curr.durationMs - CAPTURE_LEAD_MS).coerceAtLeast(0L)
                if (clampedPos >= captureStartMs) {
                    return MorphCutLiveState(
                        phase = MorphCutPhase.CAPTURE_OUTGOING,
                        junctionKey = junctionKey(curr.clipId, next.clipId),
                        alpha = 0f,
                        exposureMatch = true,
                    )
                }
            }
        }

        return MorphCutLiveState()
    }

    /**
     * Returns the effective audio fade duration (ms) at a clip edge. When the edge borders a
     * Morph Cut, guarantees at least [AUDIO_SEAM_MS] (clamped to half the clip duration) so
     * waveform clicks and room-tone pops disappear without double-voicing speech.
     */
    fun effectiveAudioSeamFadeMs(
        existingFadeMs: Long,
        hasMorphJunction: Boolean,
        clipDurationMs: Long,
    ): Long {
        val safeDur = clipDurationMs.coerceAtLeast(0L)
        val maxHalf = safeDur / 2L
        val base = existingFadeMs.coerceIn(0L, maxHalf)
        if (!hasMorphJunction || maxHalf <= 0L) return base
        return maxOf(base, minOf(AUDIO_SEAM_MS, maxHalf))
    }

    fun junctionKey(prevClipId: String, nextClipId: String): String = "$prevClipId->$nextClipId"

    private fun saturatingAdd(a: Long, b: Long): Long {
        val sum = a + b
        return if (sum < 0L) Long.MAX_VALUE else sum
    }
}

/**
 * Seamless optical-flow Morph Cut [GlEffect] shared 1:1 between live preview and Media3 export.
 *
 * Uses a pooled 2-texture GLES 2.0 pipeline (`outgoingFrame` + `outFrame`, capped at
 * `maxWorkingDimension` for 4 GB RAM devices):
 * - Captures Clip A's outgoing boundary frame right before a `MORPH_CUT` junction.
 * - Warps `outgoingFrame` continuously into Clip B's live frames using a 2-stage coarse-to-fine
 *   compass search + damped Lucas-Kanade sub-pixel refinement + 4-tap local exposure/luma match +
 *   occlusion/scene-mismatch confidence attenuation.
 * - Passes frames through untouched if the user seeks directly into Clip B without a matching
 *   captured outgoing junction key (zero stale-frame ghosting).
 */
@androidx.annotation.OptIn(UnstableApi::class)
class MorphCutGlEffect(
    private val exportWindows: List<MorphCutWindow> = emptyList(),
    private val maxWorkingDimension: Int = MorphCutMath.DEFAULT_MAX_WORKING_DIMENSION,
) : GlEffect {

    @Volatile
    private var liveState: MorphCutLiveState = MorphCutLiveState()

    fun updateLiveState(state: MorphCutLiveState) {
        liveState = state
    }

    @Throws(VideoFrameProcessingException::class)
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(
            useHdr = useHdr,
            exportWindows = exportWindows,
            liveStateProvider = { liveState },
            maxWorkingDimension = maxWorkingDimension,
        )

    private class Program(
        private val useHdr: Boolean,
        private val exportWindows: List<MorphCutWindow>,
        private val liveStateProvider: () -> MorphCutLiveState,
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
        private val morphProgram: GlProgram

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
                val createdMorph = GlProgram(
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
                morphProgram = createdMorph
            } catch (e: Exception) {
                runCatching { createdCopy?.delete() }
                throw VideoFrameProcessingException.from(e)
            }
        }

        private var outgoingFrame: GlTextureInfo? = null
        private var outFrame: GlTextureInfo? = null
        private var allocatedWidth: Int = 0
        private var allocatedHeight: Int = 0

        private var capturedJunctionKey: String = ""
        private var lockedJunctionKey: String = ""
        private var isOutputInFlight: Boolean = false
        private var isEndOfStreamPending: Boolean = false
        private var isReleased: Boolean = false

        private val texelSizeBuf = FloatArray(2)

        override fun setInputListener(inputListener: GlShaderProgram.InputListener) {
            this.inputListener = inputListener
            if (!isReleased && !isOutputInFlight) {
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
            if (isOutputInFlight) {
                inputListener.onInputFrameProcessed(inputTexture)
                dispatchError(
                    IllegalStateException(
                        "MorphCutGlEffect received input frame while output frame is still in flight",
                    ),
                )
                return
            }
            if (inputTexture.width <= 0 ||
                inputTexture.height <= 0 ||
                inputTexture.width > MorphCutMath.MAX_INPUT_DIMENSION ||
                inputTexture.height > MorphCutMath.MAX_INPUT_DIMENSION
            ) {
                inputListener.onInputFrameProcessed(inputTexture)
                dispatchError(
                    IllegalArgumentException(
                        "Unsupported morph cut frame dimensions: ${inputTexture.width}x${inputTexture.height}",
                    ),
                )
                return
            }

            var inputReturned = false
            try {
                val (workW, workH) = MorphCutMath.computeWorkingDimensions(
                    inputTexture.width,
                    inputTexture.height,
                    maxWorkingDimension,
                )
                ensureInternalTextures(glObjectsProvider, workW, workH)
                val out = outFrame ?: throw IllegalStateException("MorphCut output texture unallocated")
                val outgoing = outgoingFrame ?: throw IllegalStateException("MorphCut outgoing texture unallocated")

                val state = if (exportWindows.isNotEmpty()) {
                    MorphCutMath.evaluateExportAt(presentationTimeUs, exportWindows)
                } else {
                    liveStateProvider()
                }

                when (state.phase) {
                    MorphCutPhase.CAPTURE_OUTGOING -> {
                        // Once Clip A's EOS locks this junction key, ignore late CAPTURE_OUTGOING frames
                        // from Clip B (16 ms Main-Looper preview tick race) so Clip A's frame is never clobbered.
                        if (lockedJunctionKey.isEmpty() || lockedJunctionKey != state.junctionKey) {
                            copyTexture(inputTexture.texId, outgoing)
                            capturedJunctionKey = state.junctionKey
                        }
                        copyTexture(inputTexture.texId, out)
                    }
                    MorphCutPhase.MORPH -> {
                        if (capturedJunctionKey.isNotEmpty() && capturedJunctionKey == state.junctionKey) {
                            renderMorph(
                                prev = outgoing,
                                currTexId = inputTexture.texId,
                                out = out,
                                alpha = state.alpha,
                                exposureMatch = state.exposureMatch,
                            )
                        } else {
                            copyTexture(inputTexture.texId, out)
                        }
                    }
                    MorphCutPhase.PASS_THROUGH -> {
                        copyTexture(inputTexture.texId, out)
                    }
                }

                inputReturned = true
                inputListener.onInputFrameProcessed(inputTexture)
                isOutputInFlight = true
                outputListener.onOutputFrameAvailable(out, presentationTimeUs)
            } catch (e: Exception) {
                if (!inputReturned) {
                    runCatching { inputListener.onInputFrameProcessed(inputTexture) }
                }
                isOutputInFlight = false
                dispatchError(e)
            }
        }

        override fun releaseOutputFrame(outputTexture: GlTextureInfo) {
            if (isReleased || !isOutputInFlight) return
            isOutputInFlight = false
            if (isEndOfStreamPending) {
                isEndOfStreamPending = false
                if (capturedJunctionKey.isNotEmpty()) {
                    lockedJunctionKey = capturedJunctionKey
                }
                outputListener.onCurrentOutputStreamEnded()
            }
            inputListener.onReadyToAcceptInputFrame()
        }

        override fun signalEndOfCurrentInputStream() {
            if (isReleased) return
            if (isOutputInFlight) {
                isEndOfStreamPending = true
            } else {
                if (capturedJunctionKey.isNotEmpty()) {
                    lockedJunctionKey = capturedJunctionKey
                }
                outputListener.onCurrentOutputStreamEnded()
            }
        }

        override fun flush() {
            if (isReleased) return
            capturedJunctionKey = ""
            lockedJunctionKey = ""
            isOutputInFlight = false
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
                morphProgram.delete()
            } catch (e: Exception) {
                if (firstError == null) firstError = e
            }
            releaseInternalTextures()
            if (firstError != null) {
                throw VideoFrameProcessingException.from(firstError)
            }
        }

        private fun ensureInternalTextures(
            glObjectsProvider: GlObjectsProvider,
            width: Int,
            height: Int,
        ) {
            if (outgoingFrame != null && outFrame != null &&
                allocatedWidth == width && allocatedHeight == height
            ) {
                return
            }
            val prevOutgoing = outgoingFrame
            val hadCaptured = prevOutgoing != null && capturedJunctionKey.isNotEmpty()
            val newOutgoing = allocateTexture(glObjectsProvider, width, height)
            val newOut = allocateTexture(glObjectsProvider, width, height)
            if (hadCaptured && prevOutgoing != null) {
                // Resample captured outgoing frame into the new resolution so mixed-res clips still morph in preview.
                copyTexture(prevOutgoing.texId, newOutgoing, width, height)
            } else {
                capturedJunctionKey = ""
                lockedJunctionKey = ""
            }
            releaseInternalTextures()
            outgoingFrame = newOutgoing
            outFrame = newOut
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
            deleteTextureInfo(outgoingFrame)
            deleteTextureInfo(outFrame)
            outgoingFrame = null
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

        private fun renderMorph(
            prev: GlTextureInfo,
            currTexId: Int,
            out: GlTextureInfo,
            alpha: Float,
            exposureMatch: Boolean,
        ) {
            GlUtil.focusFramebufferUsingCurrentContext(out.fboId, out.width, out.height)
            GlUtil.clearFocusedBuffers()
            texelSizeBuf[0] = 1f / out.width.coerceAtLeast(1).toFloat()
            texelSizeBuf[1] = 1f / out.height.coerceAtLeast(1).toFloat()
            morphProgram.use()
            morphProgram.setSamplerTexIdUniform("uPrevTex", prev.texId, 0)
            morphProgram.setSamplerTexIdUniform("uCurrTex", currTexId, 1)
            morphProgram.setFloatUniform("uAlpha", alpha.coerceIn(0f, 1f))
            morphProgram.setFloatsUniform("uTexelSize", texelSizeBuf)
            morphProgram.setFloatUniform("uExposureMatch", if (exposureMatch) 1f else 0f)
            morphProgram.bindAttributesAndUniforms()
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
            "uExposureMatch",
        )

        /**
         * GLES 2.0 Seamless Morph Cut shader:
         * - 2-stage coarse-to-fine 8+4 compass search (wider 12 px coarse radius to absorb head
         *   shifts across jump cuts) + damped Lucas-Kanade sub-pixel refinement.
         * - 4-tap local luminance/exposure normalization so auto-exposure drift between takes
         *   never pops at the splice.
         * - Confidence-weighted bidirectional warp with automatic scene-mismatch attenuation so
         *   large scene cuts degrade smoothly without liquid/melting artifacts.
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
                "uniform float uExposureMatch;\n" +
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
                "  return abs(lp - lc) + 0.0012 * length(v * invTexel);\n" +
                "}\n" +
                "\n" +
                "void main() {\n" +
                "  float a = clamp(uAlpha, 0.0, 1.0);\n" +
                "  HI_FLOAT vec2 one = vec2(1.0);\n" +
                "  HI_FLOAT vec2 minTexel = vec2(0.0001);\n" +
                "  HI_FLOAT vec2 safeTexel = max(uTexelSize, minTexel);\n" +
                "  HI_FLOAT vec2 halfTexel = safeTexel * 0.5;\n" +
                "  HI_FLOAT vec2 maxUv = one - halfTexel;\n" +
                "  HI_FLOAT vec2 invTexel = one / safeTexel;\n" +
                "  HI_FLOAT vec2 uv = clamp(vTexCoord, halfTexel, maxUv);\n" +
                "  vec4 basePrev = texture2D(uPrevTex, uv);\n" +
                "  vec4 baseCurr = texture2D(uCurrTex, uv);\n" +
                "  HI_FLOAT vec2 bestFlow = vec2(0.0);\n" +
                "  float bestCost = abs(luma(basePrev.rgb) - luma(baseCurr.rgb));\n" +
                "  HI_FLOAT vec2 coarseStride = safeTexel * 12.0;\n" +
                "  for (int i = 0; i < 8; i++) {\n" +
                "    HI_FLOAT vec2 cand = searchDir(i) * coarseStride;\n" +
                "    float c = matchCost(uv, cand, a, halfTexel, maxUv, invTexel);\n" +
                "    if (c < bestCost) {\n" +
                "      bestCost = c;\n" +
                "      bestFlow = cand;\n" +
                "    }\n" +
                "  }\n" +
                "  HI_FLOAT vec2 coarseFlow = bestFlow;\n" +
                "  HI_FLOAT vec2 fineStride = safeTexel * 3.5;\n" +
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
                "  float conf = 1.0 - smoothstep(0.10, 0.42, err);\n" +
                "  if (uExposureMatch > 0.5) {\n" +
                "    HI_FLOAT vec2 expStep = safeTexel * 24.0;\n" +
                "    float lpAvg = 0.25 * (\n" +
                "      luma(texture2D(uPrevTex, clamp(uv + vec2(expStep.x, 0.0), halfTexel, maxUv)).rgb) +\n" +
                "      luma(texture2D(uPrevTex, clamp(uv - vec2(expStep.x, 0.0), halfTexel, maxUv)).rgb) +\n" +
                "      luma(texture2D(uPrevTex, clamp(uv + vec2(0.0, expStep.y), halfTexel, maxUv)).rgb) +\n" +
                "      luma(texture2D(uPrevTex, clamp(uv - vec2(0.0, expStep.y), halfTexel, maxUv)).rgb)\n" +
                "    );\n" +
                "    float lcAvg = 0.25 * (\n" +
                "      luma(texture2D(uCurrTex, clamp(uv + vec2(expStep.x, 0.0), halfTexel, maxUv)).rgb) +\n" +
                "      luma(texture2D(uCurrTex, clamp(uv - vec2(expStep.x, 0.0), halfTexel, maxUv)).rgb) +\n" +
                "      luma(texture2D(uCurrTex, clamp(uv + vec2(0.0, expStep.y), halfTexel, maxUv)).rgb) +\n" +
                "      luma(texture2D(uCurrTex, clamp(uv - vec2(0.0, expStep.y), halfTexel, maxUv)).rgb)\n" +
                "    );\n" +
                "    float ratio = clamp((lcAvg + 0.04) / (lpAvg + 0.04), 0.85, 1.18);\n" +
                "    float prevGain = mix(1.0, mix(1.0, ratio, a), conf);\n" +
                "    float currGain = mix(1.0, mix(1.0 / ratio, 1.0, a), conf);\n" +
                "    cPrev.rgb = clamp(cPrev.rgb * prevGain, 0.0, 1.0);\n" +
                "    cCurr.rgb = clamp(cCurr.rgb * currGain, 0.0, 1.0);\n" +
                "  }\n" +
                "  vec4 rawBlend = mix(basePrev, baseCurr, a);\n" +
                "  vec4 warped = mix(cPrev, cCurr, a);\n" +
                "  gl_FragColor = mix(rawBlend, warped, conf);\n" +
                "}\n"
    }
}
