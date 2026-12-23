package com.projectmediapro.app.playback.dsp

import com.projectmediapro.feature.captions.SherpaNativeLock
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.floor
import kotlin.math.min

/**
 * Thread-safe registry holding the currently installed GTCRN ONNX voice-denoise model file.
 * Updated by [com.projectmediapro.feature.captions.OnnxModelManager] on startup, download, and delete
 * so both live preview and Media3 export [AudioDspChain]s share identical 1:1 engine selection.
 */
object NeuralVoiceDenoiserRegistry {
    private val modelFileRef = AtomicReference<File?>(null)
    private val _modelAvailable = MutableStateFlow(false)
    val modelAvailable: StateFlow<Boolean> = _modelAvailable.asStateFlow()

    fun setModelFile(file: File?) {
        val valid = file?.takeIf { it.isFile && it.length() > 0L }
        modelFileRef.set(valid)
        _modelAvailable.value = valid != null
    }

    fun currentModelFile(): File? =
        modelFileRef.get()?.takeIf { it.isFile && it.length() > 0L }

    fun currentModelPath(): String? = currentModelFile()?.absolutePath

    fun isAvailable(): Boolean = currentModelFile() != null
}

/**
 * Clean backend interface decoupling [NeuralVoiceDenoiser] from `sherpa-onnx` JNI bindings
 * so streaming resampler, FIFO, warmup crossfade, and dry/wet math stay 100% pure-JVM testable.
 */
interface NeuralVoiceDenoiserBackend : AutoCloseable {
    val targetSampleRate: Int

    /**
     * Feeds mono float samples at [sampleRate] and returns the newly emitted denoised samples
     * at [targetSampleRate], or `null` if native inference was aborted/unavailable.
     */
    fun run(samples: FloatArray, sampleRate: Int): FloatArray?

    fun reset()

    override fun close()
}

/**
 * Reflective adapter over `com.k2fsa.sherpa.onnx.OnlineSpeechDenoiser` (bundled in
 * `sherpa-onnx-2.0.2.aar`) for streaming GTCRN neural speech enhancement.
 *
 * Uses reflection so host JVM unit tests run without `libsherpa-onnx-jni.so`, and coordinates
 * every native call with [SherpaNativeLock] so deleting the model in Settings mid-playback
 * never races with active ONNX inference.
 */
class ReflectiveSherpaSpeechDenoiserBackend private constructor(
    private val instance: Any,
    private val runMethod: java.lang.reflect.Method,
    private val resetMethod: java.lang.reflect.Method,
    private val releaseMethod: java.lang.reflect.Method,
    private val samplesField: java.lang.reflect.Method,
    override val targetSampleRate: Int,
) : NeuralVoiceDenoiserBackend {

    private val instanceLock = Any()

    @Volatile
    private var closed = false

    override fun run(samples: FloatArray, sampleRate: Int): FloatArray? {
        if (closed || samples.isEmpty() || SherpaNativeLock.isAbortRequested()) return null
        return synchronized(instanceLock) {
            if (closed || SherpaNativeLock.isAbortRequested()) return@synchronized null
            try {
                SherpaNativeLock.withInferenceLock {
                    if (closed || SherpaNativeLock.isAbortRequested()) return@withInferenceLock null
                    val denoisedAudio = runMethod.invoke(instance, samples, sampleRate) ?: return@withInferenceLock null
                    samplesField.invoke(denoisedAudio) as? FloatArray
                }
            } catch (_: Throwable) {
                null
            }
        }
    }

    override fun reset() {
        if (closed) return
        synchronized(instanceLock) {
            if (closed) return
            try {
                SherpaNativeLock.withInferenceLock {
                    if (!closed) {
                        resetMethod.invoke(instance)
                    }
                }
            } catch (_: Throwable) {
                // Best-effort reset; caller will continue cleanly.
            }
        }
    }

    override fun close() {
        synchronized(instanceLock) {
            if (closed) return
            closed = true
            try {
                SherpaNativeLock.withInferenceLock {
                    releaseMethod.invoke(instance)
                }
            } catch (_: Throwable) {
                // Best-effort native cleanup.
            }
        }
    }

    companion object {
        private const val DEFAULT_GTCRN_SAMPLE_RATE = 16_000

        @Volatile
        private var jniAttempted = false

        @Volatile
        private var jniLoaded = false

        private fun ensureNativeLoaded(): Boolean {
            if (!jniAttempted) {
                synchronized(this) {
                    if (!jniAttempted) {
                        jniLoaded = try {
                            System.loadLibrary("sherpa-onnx-jni")
                            true
                        } catch (_: Throwable) {
                            false
                        }
                        jniAttempted = true
                    }
                }
            }
            return jniLoaded
        }

        fun create(modelFile: File, numThreads: Int = 1): ReflectiveSherpaSpeechDenoiserBackend? {
            if (!modelFile.isFile || modelFile.length() <= 0L) return null
            if (!ensureNativeLoaded()) return null
            if (SherpaNativeLock.isAbortRequested()) return null
            return try {
                SherpaNativeLock.withInferenceLock {
                    if (SherpaNativeLock.isAbortRequested() || !modelFile.isFile) return@withInferenceLock null

                    val gtcrnCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig")
                    val modelCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig")
                    val onlineCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OnlineSpeechDenoiserConfig")
                    val denoiserClass = Class.forName("com.k2fsa.sherpa.onnx.OnlineSpeechDenoiser")
                    val denoisedAudioClass = Class.forName("com.k2fsa.sherpa.onnx.DenoisedAudio")

                    // Construct GTCRN config via Kotlin default/primary constructor + setter so minor
                    // constructor additions across sherpa-onnx patch releases never break reflection.
                    val gtcrnCfg = instantiateWithDefaults(gtcrnCfgClass) ?: return@withInferenceLock null
                    gtcrnCfgClass.getMethod("setModel", String::class.java).invoke(gtcrnCfg, modelFile.absolutePath)

                    val modelCfg = instantiateWithDefaults(modelCfgClass) ?: return@withInferenceLock null
                    modelCfgClass.getMethod("setGtcrn", gtcrnCfgClass).invoke(modelCfg, gtcrnCfg)
                    modelCfgClass.getMethod("setNumThreads", Int::class.javaPrimitiveType)
                        .invoke(modelCfg, numThreads.coerceIn(1, 2))
                    modelCfgClass.getMethod("setProvider", String::class.java).invoke(modelCfg, "cpu")
                    modelCfgClass.getMethod("setDebug", Boolean::class.javaPrimitiveType).invoke(modelCfg, false)

                    val onlineCfg = instantiateWithDefaults(onlineCfgClass) ?: return@withInferenceLock null
                    onlineCfgClass.getMethod("setModel", modelCfgClass).invoke(onlineCfg, modelCfg)

                    val assetManagerClass = Class.forName("android.content.res.AssetManager")
                    val ctor = denoiserClass.getConstructor(assetManagerClass, onlineCfgClass)
                    val instance = ctor.newInstance(null, onlineCfg)

                    val runMethod = denoiserClass.getMethod(
                        "run",
                        FloatArray::class.java,
                        Int::class.javaPrimitiveType,
                    )
                    val resetMethod = denoiserClass.getMethod("reset")
                    val releaseMethod = denoiserClass.getMethod("release")
                    val getSampleRateMethod = denoiserClass.getMethod("getSampleRate")
                    val samplesGetter = denoisedAudioClass.getMethod("getSamples")

                    val sr = (getSampleRateMethod.invoke(instance) as? Int)
                        ?.takeIf { it in 8_000..48_000 }
                        ?: DEFAULT_GTCRN_SAMPLE_RATE

                    ReflectiveSherpaSpeechDenoiserBackend(
                        instance = instance,
                        runMethod = runMethod,
                        resetMethod = resetMethod,
                        releaseMethod = releaseMethod,
                        samplesField = samplesGetter,
                        targetSampleRate = sr,
                    )
                }
            } catch (_: Throwable) {
                null
            }
        }

        private fun instantiateWithDefaults(clazz: Class<*>): Any? {
            return try {
                clazz.getConstructor().newInstance()
            } catch (_: Throwable) {
                // Fallback for Kotlin data classes whose no-arg ctor isn't emitted:
                // invoke the synthetic DefaultConstructorMarker constructor with default mask = -1.
                val markerClass = Class.forName("kotlin.jvm.internal.DefaultConstructorMarker")
                val defaultCtor = clazz.constructors.firstOrNull { ctor ->
                    val types = ctor.parameterTypes
                    types.size >= 2 &&
                        types[types.size - 1] == markerClass &&
                        types[types.size - 2] == Int::class.javaPrimitiveType
                } ?: return null
                val args = Array<Any?>(defaultCtor.parameterTypes.size) { idx ->
                    val t = defaultCtor.parameterTypes[idx]
                    when {
                        idx == defaultCtor.parameterTypes.size - 2 -> -1
                        idx == defaultCtor.parameterTypes.size - 1 -> null
                        t == Int::class.javaPrimitiveType -> 0
                        t == Float::class.javaPrimitiveType -> 0f
                        t == Boolean::class.javaPrimitiveType -> false
                        t == Long::class.javaPrimitiveType -> 0L
                        t == Double::class.javaPrimitiveType -> 0.0
                        else -> null
                    }
                }
                defaultCtor.newInstance(*args)
            }
        }
    }
}

/**
 * Streaming Offline Neural Voice Denoiser (GTCRN ONNX via `sherpa-onnx` [OnlineSpeechDenoiser]).
 *
 * - Runs per-channel streaming inference for mono/stereo (1–2 channels) with continuous-phase
 *   linear resampling (`sampleRate <-> 16 kHz`) so preview and export stay sample-exact.
 * - Uses bounded FIFO rings (`32,768` samples/channel) to keep RAM overhead tiny on 4 GB phones.
 * - Smoothly blends dry/wet by [strength] (`0f..1f`) and returns `false` if the neural backend is
 *   unavailable or aborted, letting [AudioDspChain] fall back cleanly to C++17 [NativeVoiceDenoiser].
 */
class NeuralVoiceDenoiser(
    sampleRate: Int,
    channelCount: Int,
    modelFile: File? = NeuralVoiceDenoiserRegistry.currentModelFile(),
    backendFactory: (File) -> NeuralVoiceDenoiserBackend? = { file ->
        ReflectiveSherpaSpeechDenoiserBackend.create(file, numThreads = 1)
    },
) : AutoCloseable {

    private val lock = Any()
    private val safeSampleRate = sampleRate.coerceIn(8_000, 96_000)
    private val safeChannels = channelCount.coerceIn(1, 8)
    private var channels: Array<ChannelPipeline>? = if (safeChannels in 1..MAX_NEURAL_CHANNELS && modelFile != null) {
        val created = ArrayList<ChannelPipeline>(safeChannels)
        var allOk = true
        for (c in 0 until safeChannels) {
            val backend = backendFactory(modelFile)
            if (backend == null) {
                allOk = false
                break
            }
            created.add(ChannelPipeline(safeSampleRate, backend))
        }
        if (allOk) {
            created.toTypedArray()
        } else {
            created.forEach { it.close() }
            null
        }
    } else {
        null
    }

    val isReady: Boolean
        get() = synchronized(lock) { channels != null }

    /**
     * Denoises [frameCount] interleaved float frames in-place.
     * @return `true` if neural denoising processed the buffer, or `false` if unavailable/aborted.
     */
    fun processInterleaved(pcm: FloatArray, frameCount: Int, strength: Float): Boolean {
        if (frameCount <= 0) return true
        val required = frameCount.toLong() * safeChannels.toLong()
        if (required <= 0L || required > pcm.size.toLong()) return false
        val safeStrength = if (strength.isFinite()) strength.coerceIn(0f, 1f) else 0f
        if (safeStrength <= 0.0001f) return true

        synchronized(lock) {
            val active = channels ?: return false
            // Stage per-channel denoised output first and commit to pcm only if every channel
            // succeeds, so a mid-buffer abort never leaves channel 0 double-denoised on fallback.
            for (c in 0 until safeChannels) {
                if (!active[c].stageChannel(pcm, frameCount, safeChannels, c, safeStrength)) {
                    return false
                }
            }
            for (c in 0 until safeChannels) {
                active[c].commitChannel(pcm, frameCount, safeChannels, c)
            }
            return true
        }
    }

    fun reset() {
        synchronized(lock) {
            channels?.forEach { it.reset() }
        }
    }

    override fun close() {
        synchronized(lock) {
            val active = channels
            channels = null
            active?.forEach { it.close() }
        }
    }

    private class ChannelPipeline(
        private val hostSampleRate: Int,
        private val backend: NeuralVoiceDenoiserBackend,
    ) {
        private val modelRate = backend.targetSampleRate.coerceIn(8_000, 48_000)
        private val downRatio = hostSampleRate.toDouble() / modelRate.toDouble()
        private val upRatio = modelRate.toDouble() / hostSampleRate.toDouble()

        private var downPhase = 0.0
        private var prevInSample = 0f
        private var hasPrevIn = false

        private var upPhase = 0.0
        private var prevOutSample = 0f
        private var currOutSample = 0f
        private var hasOutSamples = false
        private var warmupFadeSamples = 0

        private var dryScratch = FloatArray(0)
        private var outScratch = FloatArray(0)
        private var downScratch = FloatArray(0)
        private val wetFifo = FloatFifo(MAX_FIFO_SAMPLES)

        fun stageChannel(
            pcm: FloatArray,
            frameCount: Int,
            stride: Int,
            channelIndex: Int,
            strength: Float,
        ): Boolean {
            if (dryScratch.size < frameCount) {
                dryScratch = FloatArray(frameCount)
                outScratch = FloatArray(frameCount)
            }
            for (f in 0 until frameCount) {
                val raw = pcm[f * stride + channelIndex]
                dryScratch[f] = if (raw.isFinite()) raw.coerceIn(-4f, 4f) else 0f
            }

            // 1. Downsample dryScratch (hostSampleRate) -> modelRate with continuous phase.
            val maxDown = ((frameCount.toDouble() / downRatio).toInt() + 4).coerceAtLeast(1)
            if (downScratch.size < maxDown) {
                downScratch = FloatArray(maxDown)
            }
            val downCount = downsampleContinuous(dryScratch, frameCount, downScratch)

            // 2. Run stateful streaming ONNX denoiser at modelRate.
            if (downCount > 0) {
                val feed = if (downCount == downScratch.size) downScratch else downScratch.copyOf(downCount)
                val enhanced = backend.run(feed, modelRate) ?: return false
                for (i in enhanced.indices) {
                    val v = enhanced[i]
                    wetFifo.push(if (v.isFinite()) v.coerceIn(-4f, 4f) else 0f)
                }
            }

            // 3. Upsample wetFifo (modelRate) -> hostSampleRate and stage blended dry/wet output.
            for (f in 0 until frameCount) {
                val dry = dryScratch[f]
                val wet = popUpsampledOrDry(dry)
                val blended = dry * (1f - strength) + wet * strength
                outScratch[f] = if (blended.isFinite()) blended.coerceIn(-4f, 4f) else dry
            }
            return true
        }

        fun commitChannel(
            pcm: FloatArray,
            frameCount: Int,
            stride: Int,
            channelIndex: Int,
        ) {
            for (f in 0 until frameCount) {
                pcm[f * stride + channelIndex] = outScratch[f]
            }
        }

        private fun downsampleContinuous(src: FloatArray, count: Int, dst: FloatArray): Int {
            if (hostSampleRate == modelRate) {
                src.copyInto(dst, 0, 0, count)
                if (count > 0) {
                    prevInSample = src[count - 1]
                    hasPrevIn = true
                }
                return count
            }
            var outIdx = 0
            var pos = downPhase
            while (pos < count && outIdx < dst.size) {
                val i0 = floor(pos).toInt()
                val frac = (pos - i0).toFloat().coerceIn(0f, 1f)
                val s0 = if (i0 < 0) {
                    if (hasPrevIn) prevInSample else src[0]
                } else {
                    src[i0.coerceIn(0, count - 1)]
                }
                val s1 = src[(i0 + 1).coerceIn(0, count - 1)]
                dst[outIdx++] = s0 + (s1 - s0) * frac
                pos += downRatio
            }
            downPhase = pos - count
            if (count > 0) {
                prevInSample = src[count - 1]
                hasPrevIn = true
            }
            return outIdx
        }

        private fun popUpsampledOrDry(dryFallback: Float): Float {
            if (!hasOutSamples) {
                if (wetFifo.size < 2) return dryFallback
                prevOutSample = wetFifo.pop()
                currOutSample = wetFifo.pop()
                hasOutSamples = true
                upPhase = 0.0
                warmupFadeSamples = WARMUP_FADE_FRAMES
            }
            while (upPhase >= 1.0) {
                if (wetFifo.isEmpty) {
                    // Hold last denoised sample cleanly until next 16ms hop arrives.
                    upPhase = 1.0
                    break
                }
                prevOutSample = currOutSample
                currOutSample = wetFifo.pop()
                upPhase -= 1.0
            }
            val frac = upPhase.toFloat().coerceIn(0f, 1f)
            val wet = prevOutSample + (currOutSample - prevOutSample) * frac
            upPhase += upRatio
            if (warmupFadeSamples > 0) {
                val progress = 1f - (warmupFadeSamples.toFloat() / WARMUP_FADE_FRAMES.toFloat())
                warmupFadeSamples--
                return dryFallback * (1f - progress) + wet * progress
            }
            return wet
        }

        fun reset() {
            downPhase = 0.0
            prevInSample = 0f
            hasPrevIn = false
            upPhase = 0.0
            prevOutSample = 0f
            currOutSample = 0f
            hasOutSamples = false
            warmupFadeSamples = 0
            wetFifo.clear()
            backend.reset()
        }

        fun close() {
            wetFifo.clear()
            backend.close()
        }
    }

    private class FloatFifo(private val capacity: Int) {
        private val buf = FloatArray(capacity)
        private var head = 0
        private var tail = 0
        var size: Int = 0
            private set

        val isEmpty: Boolean get() = size == 0

        fun push(value: Float) {
            if (size == capacity) {
                // Drop oldest sample on overflow so memory stays strictly bounded.
                head = (head + 1) % capacity
                size--
            }
            buf[tail] = value
            tail = (tail + 1) % capacity
            size++
        }

        fun pop(): Float {
            if (size == 0) return 0f
            val v = buf[head]
            head = (head + 1) % capacity
            size--
            return v
        }

        fun clear() {
            head = 0
            tail = 0
            size = 0
        }
    }

    companion object {
        private const val MAX_NEURAL_CHANNELS = 2
        private const val MAX_FIFO_SAMPLES = 32_768
        private const val WARMUP_FADE_FRAMES = 64
    }
}
