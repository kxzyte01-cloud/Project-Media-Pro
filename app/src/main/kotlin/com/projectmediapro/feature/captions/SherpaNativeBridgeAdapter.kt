package com.projectmediapro.feature.captions

import android.content.res.AssetManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class SherpaAsrModelKind {
    OMNILINGUAL_CTC,
    SENSE_VOICE,
    ZIPFORMER_CTC,
    PARAKEET_TDT_EN,
}

/**
 * Clean backend contract decoupling LyricsIsolationAndAlignEngine from concrete sherpa-onnx
 * JNI/Kotlin binding signatures so unit tests and future sherpa-onnx upgrades remain isolated.
 */
interface SherpaBackend {
    fun isNativeRuntimeAvailable(): Boolean
    fun isSourceSeparationSupported(): Boolean = false

    suspend fun separateVocals(
        stereo: StereoAudioBuffer,
        spleeterModelDir: File,
    ): StereoAudioBuffer?

    suspend fun separateVocalsWithProgress(
        stereo: StereoAudioBuffer,
        spleeterModelDir: File,
        enableStudioPass: Boolean = false,
        onProgress: ((Int) -> Unit)? = null,
    ): StereoAudioBuffer? = separateVocals(stereo, spleeterModelDir)

    suspend fun separateVocalsUvr(
        stereo: StereoAudioBuffer,
        uvrModelFile: File,
        enableStudioPass: Boolean = false,
        onProgress: ((Int) -> Unit)? = null,
    ): StereoAudioBuffer? = null

    suspend fun detectVoicedSegments(
        mono16k: FloatArray,
        sileroVadFile: File,
    ): List<VoicedSampleSegment>?

    suspend fun detectVoicedSegments(
        mono16k: FloatArray,
        sileroVadFile: File,
        threshold: Float,
        minSilenceDurationSec: Float,
    ): List<VoicedSampleSegment>? = detectVoicedSegments(mono16k, sileroVadFile)

    suspend fun forceAlignEnglish(
        mono16k: FloatArray,
        cleanedText: String,
        mfaModelDir: File,
    ): List<TimedAcousticToken>?

    suspend fun transcribeOffline(
        mono16k: FloatArray,
        modelDir: File,
        modelKind: SherpaAsrModelKind,
        voicedSegments: List<VoicedSampleSegment> = emptyList(),
        onChunkProgress: ((Int) -> Unit)? = null,
    ): List<TimedAcousticToken>?
}

/**
 * Live native runtime bridge to sherpa-onnx-2.0.2.aar using compiler-verified javap signatures:
 * - Vad + SileroVadModelConfig + VadModelConfig
 * - ForcedAligner + ForcedAlignerConfig + ForcedAlignmentResult
 * - OfflineRecognizer + OfflineRecognizerConfig + OfflineModelConfig
 *   (NVIDIA Parakeet TDT 0.6B v2, Omnilingual 300M CTC, SenseVoice, Zipformer CTC)
 *
 * Hardened for 4 GB RAM devices (realme C53):
 * - Slices ASR input into <= 12-second voiced windows so Wav2Vec2/Omnilingual O(T^2) attention
 *   memory stays bounded instead of OOM-crashing on multi-minute tracks.
 * - Uses 1 ORT intra-op thread for 300M Omnilingual and 0.6B Parakeet TDT models to minimize native arena scratchpad.
 * - Releases every OfflineStream per chunk and guards against OutOfMemoryError cleanly.
 */
/**
 * Coordinates sherpa-onnx native model file access between active inference (shared read lock)
 * and model deletion / directory promotion in [OnnxModelManager] (exclusive write lock).
 */
object SherpaNativeLock {
    private val rwLock = ReentrantReadWriteLock()

    fun <T> withInferenceLock(block: () -> T): T = rwLock.read(block)

    fun <T> withModelMutationLock(block: () -> T): T = rwLock.write(block)
}

class ReflectiveSherpaBackend : SherpaBackend {

    private val nativeLoaded: Boolean by lazy {
        try {
            System.loadLibrary("sherpa-onnx-jni")
            true
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "sherpa-onnx-jni unavailable: ${e.message}")
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "sherpa-onnx-jni blocked: ${e.message}")
            false
        }
    }

    override fun isNativeRuntimeAvailable(): Boolean = nativeLoaded

    override fun isSourceSeparationSupported(): Boolean =
        SherpaSourceSeparationNativeBridge.isAvailable()

    override suspend fun separateVocals(
        stereo: StereoAudioBuffer,
        spleeterModelDir: File,
    ): StereoAudioBuffer? = separateVocalsWithProgress(stereo, spleeterModelDir, enableStudioPass = false, onProgress = null)

    override suspend fun separateVocalsWithProgress(
        stereo: StereoAudioBuffer,
        spleeterModelDir: File,
        enableStudioPass: Boolean,
        onProgress: ((Int) -> Unit)?,
    ): StereoAudioBuffer? {
        if (stereo.isEmpty || !spleeterModelDir.isDirectory || !SherpaSourceSeparationNativeBridge.isAvailable()) {
            return null
        }
        val vocalsFile = resolveNamedOnnxFile(spleeterModelDir, "vocals.fp16.onnx", "vocals.onnx") ?: return null
        val accompanimentFile = resolveNamedOnnxFile(spleeterModelDir, "accompaniment.fp16.onnx", "accompaniment.onnx") ?: return null
        val ctx = coroutineContext
        ctx.ensureActive()

        var handle = 0L
        return try {
            handle = SherpaNativeLock.withInferenceLock {
                SherpaSourceSeparationNativeBridge.createSpleeter(
                    vocalsModelFile = vocalsFile,
                    accompanimentModelFile = accompanimentFile,
                    numThreads = 2,
                )
            }
            if (handle == 0L) return null
            VocalIsolationChunkedProcessor.separateStereoChunked(
                stereo = stereo,
                config = VocalIsolationChunkedProcessor.SPLEETER_DEFAULT.copy(
                    enablePolarityDenoise = enableStudioPass,
                    enableShiftPass = enableStudioPass,
                ),
                onProgress = onProgress,
                checkCancelled = { ctx.ensureActive() },
            ) { chunkLeft, chunkRight, sr ->
                SherpaNativeLock.withInferenceLock {
                    SherpaSourceSeparationNativeBridge.processStereoVocals(handle, chunkLeft, chunkRight, sr)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "OOM during Spleeter vocal separation: ${e.message}")
            null
        } catch (t: Throwable) {
            Log.w(TAG, "Spleeter vocal separation failed: ${t.message}")
            null
        } finally {
            if (handle != 0L) {
                SherpaNativeLock.withInferenceLock {
                    runCatching { SherpaSourceSeparationNativeBridge.destroy(handle) }
                }
            }
        }
    }

    override suspend fun separateVocalsUvr(
        stereo: StereoAudioBuffer,
        uvrModelFile: File,
        enableStudioPass: Boolean,
        onProgress: ((Int) -> Unit)?,
    ): StereoAudioBuffer? {
        if (stereo.isEmpty || !uvrModelFile.isFile || !SherpaSourceSeparationNativeBridge.isAvailable()) {
            return null
        }
        val ctx = coroutineContext
        ctx.ensureActive()

        var handle = 0L
        return try {
            handle = SherpaNativeLock.withInferenceLock {
                SherpaSourceSeparationNativeBridge.createUvr(
                    uvrModelFile = uvrModelFile,
                    numThreads = 2,
                )
            }
            if (handle == 0L) return null
            VocalIsolationChunkedProcessor.separateStereoChunked(
                stereo = stereo,
                config = VocalIsolationChunkedProcessor.UVR_MDXNET_DEFAULT.copy(
                    enablePolarityDenoise = enableStudioPass,
                    enableShiftPass = enableStudioPass,
                ),
                onProgress = onProgress,
                checkCancelled = { ctx.ensureActive() },
            ) { chunkLeft, chunkRight, sr ->
                SherpaNativeLock.withInferenceLock {
                    SherpaSourceSeparationNativeBridge.processStereoVocals(handle, chunkLeft, chunkRight, sr)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "OOM during UVR MDX-Net vocal separation: ${e.message}")
            null
        } catch (t: Throwable) {
            Log.w(TAG, "UVR MDX-Net vocal separation failed: ${t.message}")
            null
        } finally {
            if (handle != 0L) {
                SherpaNativeLock.withInferenceLock {
                    runCatching { SherpaSourceSeparationNativeBridge.destroy(handle) }
                }
            }
        }
    }

    override suspend fun detectVoicedSegments(
        mono16k: FloatArray,
        sileroVadFile: File,
    ): List<VoicedSampleSegment>? = detectVoicedSegments(
        mono16k = mono16k,
        sileroVadFile = sileroVadFile,
        threshold = 0.22f,
        minSilenceDurationSec = 0.55f,
    )

    override suspend fun detectVoicedSegments(
        mono16k: FloatArray,
        sileroVadFile: File,
        threshold: Float,
        minSilenceDurationSec: Float,
    ): List<VoicedSampleSegment>? {
        if (!sileroVadFile.isFile || mono16k.isEmpty() || !nativeLoaded) return null
        val ctx = coroutineContext
        ctx.ensureActive()

        return SherpaNativeLock.withInferenceLock {
            var vadInstance: Any? = null
            try {
            val sileroCls = loadClass("com.k2fsa.sherpa.onnx.SileroVadModelConfig") ?: return@withInferenceLock null
            val vadCfgCls = loadClass("com.k2fsa.sherpa.onnx.VadModelConfig") ?: return@withInferenceLock null
            val vadCls = loadClass("com.k2fsa.sherpa.onnx.Vad") ?: return@withInferenceLock null

            val sileroCfg = sileroCls.getDeclaredConstructor().newInstance()
            sileroCls.getMethod("setModel", String::class.java).invoke(sileroCfg, sileroVadFile.absolutePath)
            sileroCls.getMethod("setThreshold", Float::class.javaPrimitiveType).invoke(sileroCfg, threshold.coerceIn(0.05f, 0.95f))
            sileroCls.getMethod("setMinSilenceDuration", Float::class.javaPrimitiveType).invoke(sileroCfg, minSilenceDurationSec.coerceIn(0.05f, 5.0f))
            sileroCls.getMethod("setMinSpeechDuration", Float::class.javaPrimitiveType).invoke(sileroCfg, 0.15f)
            sileroCls.getMethod("setWindowSize", Int::class.javaPrimitiveType).invoke(sileroCfg, VAD_WINDOW_SIZE)

            val vadCfg = vadCfgCls.getDeclaredConstructor().newInstance()
            vadCfgCls.getMethod("setSileroVadModelConfig", sileroCls).invoke(vadCfg, sileroCfg)
            vadCfgCls.getMethod("setSampleRate", Int::class.javaPrimitiveType).invoke(vadCfg, SAMPLE_RATE_HZ)
            vadCfgCls.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(vadCfg, 1)
            vadCfgCls.getMethod("setProvider", String::class.java).invoke(vadCfg, "cpu")
            vadCfgCls.getMethod("setDebug", Boolean::class.javaPrimitiveType).invoke(vadCfg, false)

            val vad: Any = vadCls.getConstructor(AssetManager::class.java, vadCfgCls).newInstance(null, vadCfg)
                ?: return@withInferenceLock null
            vadInstance = vad

            val acceptMethod = vadCls.getMethod("acceptWaveform", FloatArray::class.java)
            val flushMethod = vadCls.getMethod("flush")
            val emptyMethod = vadCls.getMethod("empty")
            val frontMethod = vadCls.getMethod("front")
            val popMethod = vadCls.getMethod("pop")

            val segments = mutableListOf<VoicedSampleSegment>()
            var offset = 0
            while (offset < mono16k.size) {
                ctx.ensureActive()
                val end = min(mono16k.size, offset + VAD_WINDOW_SIZE)
                val chunk = mono16k.copyOfRange(offset, end)
                acceptMethod.invoke(vad, chunk)
                drainVadSegments(vad, emptyMethod, frontMethod, popMethod, segments)
                offset = end
            }
            flushMethod.invoke(vad)
            drainVadSegments(vad, emptyMethod, frontMethod, popMethod, segments)
            segments
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "Silero VAD OOM: ${oom.message}")
            null
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "Silero VAD native link failure: ${e.message}")
            null
        } catch (e: InvocationTargetException) {
            val cause = e.targetException ?: e
            Log.w(TAG, "Silero VAD native invocation failed: ${cause.javaClass.simpleName}: ${cause.message}")
            null
        } catch (e: Exception) {
            Log.w(TAG, "Silero VAD inference failed: ${e.javaClass.simpleName}")
            null
        } finally {
            safeRelease(vadInstance)
        } }
    }

    override suspend fun forceAlignEnglish(
        mono16k: FloatArray,
        cleanedText: String,
        mfaModelDir: File,
    ): List<TimedAcousticToken>? {
        val lexiconFile = File(mfaModelDir, "lexicon.txt")
        if (!File(mfaModelDir, "meta.json").isFile ||
            !lexiconFile.isFile ||
            mono16k.isEmpty() ||
            mono16k.size > MAX_MFA_SAMPLES ||
            cleanedText.isBlank() ||
            !nativeLoaded
        ) {
            return null
        }
        val ctx = coroutineContext
        ctx.ensureActive()

        return SherpaNativeLock.withInferenceLock {
            var aligner: Any? = null
            var stream: Any? = null
            try {
            val cfgCls = loadClass("com.k2fsa.sherpa.onnx.ForcedAlignerConfig") ?: return@withInferenceLock null
            val alignerCls = loadClass("com.k2fsa.sherpa.onnx.ForcedAligner") ?: return@withInferenceLock null

            val cfg = cfgCls.getDeclaredConstructor().newInstance()
            cfgCls.getMethod("setModelDir", String::class.java).invoke(cfg, mfaModelDir.absolutePath)
            cfgCls.getMethod("setLexicon", String::class.java).invoke(cfg, lexiconFile.absolutePath)
            cfgCls.getMethod("setDebug", Boolean::class.javaPrimitiveType).invoke(cfg, false)

            val createdAligner: Any = alignerCls.getConstructor(AssetManager::class.java, cfgCls).newInstance(null, cfg)
                ?: return@withInferenceLock null
            aligner = createdAligner
            val createdStream: Any = alignerCls.getMethod("createStream").invoke(createdAligner) ?: return@withInferenceLock null
            stream = createdStream
            val streamCls = createdStream.javaClass
            streamCls.getMethod("acceptWaveform", FloatArray::class.java, Int::class.javaPrimitiveType)
                .invoke(createdStream, mono16k, SAMPLE_RATE_HZ)

            ctx.ensureActive()
            val result = alignerCls.getMethod("compute", streamCls, String::class.java)
                .invoke(createdAligner, createdStream, cleanedText) ?: return@withInferenceLock null

            val tiers = result.javaClass.getMethod("getTiers").invoke(result) as? List<*> ?: return@withInferenceLock null
            val wordTier = tiers.firstOrNull { tier ->
                val name = tier?.javaClass?.getMethod("getName")?.invoke(tier) as? String
                name.equals("words", ignoreCase = true)
            } ?: tiers.firstOrNull() ?: return@withInferenceLock null

            val intervals = wordTier.javaClass.getMethod("getIntervals").invoke(wordTier) as? List<*> ?: return@withInferenceLock null
            intervals.mapNotNull { interval ->
                if (interval == null) return@mapNotNull null
                val start = (interval.javaClass.getMethod("getStart").invoke(interval) as? Number)?.toDouble() ?: return@mapNotNull null
                val end = (interval.javaClass.getMethod("getEnd").invoke(interval) as? Number)?.toDouble() ?: return@mapNotNull null
                val text = (interval.javaClass.getMethod("getText").invoke(interval) as? String)?.trim().orEmpty()
                if (text.isEmpty() || text == "<eps>" || text == "sil" || text == "spn") {
                    null
                } else {
                    TimedAcousticToken(text = text, startSec = start, endSec = end)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "ForcedAligner OOM: ${oom.message}")
            null
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "ForcedAligner native link failure: ${e.message}")
            null
        } catch (e: InvocationTargetException) {
            val cause = e.targetException ?: e
            Log.w(TAG, "ForcedAligner native invocation failed: ${cause.javaClass.simpleName}: ${cause.message}")
            null
        } catch (e: Exception) {
            Log.w(TAG, "ForcedAligner inference failed: ${e.javaClass.simpleName}")
            null
        } finally {
            safeRelease(stream)
            safeRelease(aligner)
        } }
    }

    override suspend fun transcribeOffline(
        mono16k: FloatArray,
        modelDir: File,
        modelKind: SherpaAsrModelKind,
        voicedSegments: List<VoicedSampleSegment>,
        onChunkProgress: ((Int) -> Unit)?,
    ): List<TimedAcousticToken>? {
        val tokensFile = File(modelDir, "tokens.txt")
        if (!tokensFile.isFile || mono16k.isEmpty() || !nativeLoaded) return null
        val singleModelFile = if (modelKind != SherpaAsrModelKind.PARAKEET_TDT_EN) {
            resolveOnnxModelFile(modelDir) ?: return null
        } else {
            null
        }
        val parakeetEncoder = if (modelKind == SherpaAsrModelKind.PARAKEET_TDT_EN) {
            resolveNamedOnnxFile(modelDir, "encoder.int8.onnx", "encoder.onnx") ?: return null
        } else {
            null
        }
        val parakeetDecoder = if (modelKind == SherpaAsrModelKind.PARAKEET_TDT_EN) {
            resolveNamedOnnxFile(modelDir, "decoder.int8.onnx", "decoder.onnx") ?: return null
        } else {
            null
        }
        val parakeetJoiner = if (modelKind == SherpaAsrModelKind.PARAKEET_TDT_EN) {
            resolveNamedOnnxFile(modelDir, "joiner.int8.onnx", "joiner.onnx") ?: return null
        } else {
            null
        }
        val ctx = coroutineContext
        ctx.ensureActive()

        val chunkCap = if (modelKind == SherpaAsrModelKind.PARAKEET_TDT_EN) {
            MAX_PARAKEET_CHUNK_SAMPLES
        } else {
            MAX_ASR_CHUNK_SAMPLES
        }
        val windows = buildDecodeWindows(mono16k.size, voicedSegments, maxChunkSamples = chunkCap, samples = mono16k)
            .filterNot { isRangeNearSilent(mono16k, it.startSample, it.endSample) }
        if (windows.isEmpty()) return emptyList()

        return SherpaNativeLock.withInferenceLock {
            var recognizer: Any? = null
            try {
            val modelCfgCls = loadClass("com.k2fsa.sherpa.onnx.OfflineModelConfig") ?: return@withInferenceLock null
            val recCfgCls = loadClass("com.k2fsa.sherpa.onnx.OfflineRecognizerConfig") ?: return@withInferenceLock null
            val recCls = loadClass("com.k2fsa.sherpa.onnx.OfflineRecognizer") ?: return@withInferenceLock null

            val threads = if (modelKind == SherpaAsrModelKind.OMNILINGUAL_CTC || modelKind == SherpaAsrModelKind.PARAKEET_TDT_EN) 1 else 2
            val modelCfg = modelCfgCls.getDeclaredConstructor().newInstance()
            modelCfgCls.getMethod("setTokens", String::class.java).invoke(modelCfg, tokensFile.absolutePath)
            modelCfgCls.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(modelCfg, threads)
            modelCfgCls.getMethod("setProvider", String::class.java).invoke(modelCfg, "cpu")
            modelCfgCls.getMethod("setDebug", Boolean::class.javaPrimitiveType).invoke(modelCfg, false)

            when (modelKind) {
                SherpaAsrModelKind.OMNILINGUAL_CTC -> {
                    val modelFile = singleModelFile ?: return@withInferenceLock null
                    val subCls = loadClass("com.k2fsa.sherpa.onnx.OfflineOmnilingualAsrCtcModelConfig") ?: return@withInferenceLock null
                    val sub = subCls.getDeclaredConstructor().newInstance()
                    subCls.getMethod("setModel", String::class.java).invoke(sub, modelFile.absolutePath)
                    modelCfgCls.getMethod("setOmnilingual", subCls).invoke(modelCfg, sub)
                }
                SherpaAsrModelKind.SENSE_VOICE -> {
                    val modelFile = singleModelFile ?: return@withInferenceLock null
                    val subCls = loadClass("com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig") ?: return@withInferenceLock null
                    val sub = subCls.getDeclaredConstructor().newInstance()
                    subCls.getMethod("setModel", String::class.java).invoke(sub, modelFile.absolutePath)
                    subCls.getMethod("setLanguage", String::class.java).invoke(sub, "auto")
                    subCls.getMethod("setUseInverseTextNormalization", Boolean::class.javaPrimitiveType).invoke(sub, true)
                    modelCfgCls.getMethod("setSenseVoice", subCls).invoke(modelCfg, sub)
                }
                SherpaAsrModelKind.ZIPFORMER_CTC -> {
                    val modelFile = singleModelFile ?: return@withInferenceLock null
                    val subCls = loadClass("com.k2fsa.sherpa.onnx.OfflineZipformerCtcModelConfig") ?: return@withInferenceLock null
                    val sub = subCls.getDeclaredConstructor().newInstance()
                    subCls.getMethod("setModel", String::class.java).invoke(sub, modelFile.absolutePath)
                    val setter = modelCfgCls.methods.firstOrNull { m ->
                        m.parameterCount == 1 && m.parameterTypes[0] == subCls
                    } ?: return@withInferenceLock null
                    setter.invoke(modelCfg, sub)
                }
                SherpaAsrModelKind.PARAKEET_TDT_EN -> {
                    val encoderFile = parakeetEncoder ?: return@withInferenceLock null
                    val decoderFile = parakeetDecoder ?: return@withInferenceLock null
                    val joinerFile = parakeetJoiner ?: return@withInferenceLock null
                    val subCls = loadClass("com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig") ?: return@withInferenceLock null
                    val sub = subCls.getDeclaredConstructor().newInstance()
                    subCls.getMethod("setEncoder", String::class.java).invoke(sub, encoderFile.absolutePath)
                    subCls.getMethod("setDecoder", String::class.java).invoke(sub, decoderFile.absolutePath)
                    subCls.getMethod("setJoiner", String::class.java).invoke(sub, joinerFile.absolutePath)
                    modelCfgCls.getMethod("setTransducer", subCls).invoke(modelCfg, sub)
                    modelCfgCls.getMethod("setModelType", String::class.java).invoke(modelCfg, "nemo_transducer")
                }
            }

            val recCfg = recCfgCls.getDeclaredConstructor().newInstance()
            recCfgCls.getMethod("setModelConfig", modelCfgCls).invoke(recCfg, modelCfg)
            recCfgCls.getMethod("setDecodingMethod", String::class.java).invoke(recCfg, "greedy_search")

            val createdRecognizer: Any = recCls.getConstructor(AssetManager::class.java, recCfgCls).newInstance(null, recCfg)
                ?: return@withInferenceLock null
            recognizer = createdRecognizer
            val createStreamMethod = recCls.getMethod("createStream")
            val allTokens = ArrayList<TimedAcousticToken>()

            for ((chunkIdx, window) in windows.withIndex()) {
                ctx.ensureActive()
                val slice = mono16k.copyOfRange(window.startSample, window.endSample)
                val chunkOffsetSec = window.startSample / SAMPLE_RATE_HZ.toDouble()
                val chunkDurationSec = slice.size / SAMPLE_RATE_HZ.toDouble()

                var stream: Any? = null
                try {
                    val createdStream: Any = createStreamMethod.invoke(createdRecognizer) ?: continue
                    stream = createdStream
                    val streamCls = createdStream.javaClass
                    streamCls.getMethod("acceptWaveform", FloatArray::class.java, Int::class.javaPrimitiveType)
                        .invoke(createdStream, slice, SAMPLE_RATE_HZ)

                    ctx.ensureActive()
                    recCls.getMethod("decode", streamCls).invoke(createdRecognizer, createdStream)
                    val result = recCls.getMethod("getResult", streamCls).invoke(createdRecognizer, createdStream) ?: continue

                    val tokens = result.javaClass.getMethod("getTokens").invoke(result) as? Array<*> ?: emptyArray<Any?>()
                    val timestamps = result.javaClass.getMethod("getTimestamps").invoke(result) as? FloatArray ?: FloatArray(0)
                    val durations = result.javaClass.getMethod("getDurations").invoke(result) as? FloatArray ?: FloatArray(0)
                    val fullText = (result.javaClass.getMethod("getText").invoke(result) as? String).orEmpty()

                    val tokenStrings = tokens.map { it?.toString().orEmpty() }
                    val merged = mergeCtcTokensToWords(
                        tokens = tokenStrings,
                        timestamps = timestamps,
                        durations = durations,
                        audioDurationSec = chunkDurationSec,
                    )
                    val chunkWords = if (merged.isNotEmpty()) {
                        merged
                    } else {
                        fallbackSplitFullText(fullText, chunkDurationSec)
                    }
                    for (w in chunkWords) {
                        allTokens.add(
                            TimedAcousticToken(
                                text = w.text,
                                startSec = w.startSec + chunkOffsetSec,
                                endSec = w.endSec + chunkOffsetSec,
                            ),
                        )
                    }
                } finally {
                    safeRelease(stream)
                    onChunkProgress?.invoke(((chunkIdx + 1) * 100) / windows.size)
                }
            }
            allTokens
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "OfflineRecognizer OOM ($modelKind): ${oom.message}")
            null
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "OfflineRecognizer native link failure: ${e.message}")
            null
        } catch (e: InvocationTargetException) {
            val cause = e.targetException ?: e
            Log.w(TAG, "OfflineRecognizer native invocation failed: ${cause.javaClass.simpleName}: ${cause.message}")
            null
        } catch (e: Exception) {
            Log.w(TAG, "OfflineRecognizer inference failed: ${e.javaClass.simpleName}")
            null
        } finally {
            safeRelease(recognizer)
        } }
    }

    private fun drainVadSegments(
        vadInstance: Any,
        emptyMethod: java.lang.reflect.Method,
        frontMethod: java.lang.reflect.Method,
        popMethod: java.lang.reflect.Method,
        out: MutableList<VoicedSampleSegment>,
    ) {
        while (emptyMethod.invoke(vadInstance) == false) {
            val seg = frontMethod.invoke(vadInstance)
            popMethod.invoke(vadInstance)
            if (seg != null) {
                val start = (seg.javaClass.getMethod("getStart").invoke(seg) as? Number)?.toInt() ?: 0
                val samples = seg.javaClass.getMethod("getSamples").invoke(seg) as? FloatArray
                val len = samples?.size ?: 0
                if (len > 0) {
                    out.add(VoicedSampleSegment(startSample = max(0, start), endSample = max(0, start) + len))
                }
            }
        }
    }

    private fun resolveOnnxModelFile(dir: File): File? {
        val int8 = File(dir, "model.int8.onnx")
        if (int8.isFile) return int8
        val fp32 = File(dir, "model.onnx")
        if (fp32.isFile) return fp32
        return dir.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".onnx", ignoreCase = true) }
    }

    private fun resolveNamedOnnxFile(dir: File, primary: String, fallback: String): File? {
        val p = File(dir, primary)
        if (p.isFile && p.length() > 0L) return p
        val f = File(dir, fallback)
        return if (f.isFile && f.length() > 0L) f else null
    }

    private fun loadClass(fqcn: String): Class<*>? = try {
        Class.forName(fqcn, true, ReflectiveSherpaBackend::class.java.classLoader)
    } catch (_: ClassNotFoundException) {
        null
    } catch (_: LinkageError) {
        null
    }

    private fun safeRelease(instance: Any?) {
        if (instance == null) return
        try {
            instance.javaClass.getMethod("release").invoke(instance)
        } catch (_: Exception) {
            // Best-effort native release.
        }
    }

    private fun isRangeNearSilent(samples: FloatArray, start: Int, end: Int): Boolean {
        val lo = start.coerceIn(0, samples.size)
        val hi = end.coerceIn(lo, samples.size)
        var i = lo
        while (i < hi) {
            val s = samples[i]
            if (s.isFinite() && abs(s) > 0.002f) return false
            i += 4
        }
        return true
    }

    companion object {
        private const val TAG = "SherpaNativeBridge"
        private const val SAMPLE_RATE_HZ = 16_000
        private val SENSEVOICE_TAG_REGEX = Regex("<\\|[^|]*\\|>")
        private const val VAD_WINDOW_SIZE = 512

        // 12-second decode cap cuts Wav2Vec2/Omnilingual O(T^2) attention peak RAM by >55% vs 18s
        // so 300M int8 models stay safe on 4 GB RAM devices (realme C53).
        const val MAX_ASR_CHUNK_SAMPLES = SAMPLE_RATE_HZ * 12
        // FastConformer-TDT handles 20s windows safely on 4 GB RAM with fewer mid-phrase cuts.
        const val MAX_PARAKEET_CHUNK_SAMPLES = SAMPLE_RATE_HZ * 20
        private const val MAX_GAP_MERGE_SAMPLES = SAMPLE_RATE_HZ * 1
        private const val SPLIT_SEARCH_TAIL_SAMPLES = (SAMPLE_RATE_HZ * 25) / 10 // 2.5s trough search
        private const val TROUGH_FRAME_SAMPLES = (SAMPLE_RATE_HZ * 80) / 1000 // 80 ms energy frame

        // 8-minute cap for English MFA (matches MAX_LYRICS_MONO_SAMPLES so 5-8 min songs align cleanly).
        private const val MAX_MFA_SAMPLES = SAMPLE_RATE_HZ * 60 * 8

        /**
         * Coalesces voiced segments separated by short breaths (< 1s) when the combined span
         * fits within [maxChunkSamples], then splits any longer span into <= [maxChunkSamples]
         * windows so Omnilingual 300M CTC never hits OOM on multi-minute tracks.
         */
        fun buildDecodeWindows(
            totalSamples: Int,
            voicedSegments: List<VoicedSampleSegment>,
            maxChunkSamples: Int = MAX_ASR_CHUNK_SAMPLES,
            samples: FloatArray? = null,
        ): List<VoicedSampleSegment> {
            if (totalSamples <= 0 || maxChunkSamples <= 0) return emptyList()
            val clean = voicedSegments
                .map {
                    VoicedSampleSegment(
                        startSample = it.startSample.coerceIn(0, totalSamples),
                        endSample = it.endSample.coerceIn(0, totalSamples),
                    )
                }
                .filter { it.endSample > it.startSample }
                .sortedBy { it.startSample }

            val baseRanges = if (clean.isEmpty()) {
                listOf(VoicedSampleSegment(0, totalSamples))
            } else {
                val coalesced = mutableListOf(clean.first())
                for (i in 1 until clean.size) {
                    val prev = coalesced.last()
                    val next = clean[i]
                    val mergedEnd = max(prev.endSample, next.endSample)
                    if (next.startSample - prev.endSample <= MAX_GAP_MERGE_SAMPLES &&
                        mergedEnd - prev.startSample <= maxChunkSamples
                    ) {
                        coalesced[coalesced.lastIndex] = VoicedSampleSegment(
                            startSample = prev.startSample,
                            endSample = mergedEnd,
                        )
                    } else {
                        val clampedStart = max(prev.endSample, next.startSample)
                        if (next.endSample > clampedStart) {
                            coalesced.add(VoicedSampleSegment(clampedStart, next.endSample))
                        }
                    }
                }
                coalesced
            }

            val windows = ArrayList<VoicedSampleSegment>()
            for (seg in baseRanges) {
                var cursor = seg.startSample
                while (cursor < seg.endSample) {
                    val rawEnd = min(seg.endSample, cursor + maxChunkSamples)
                    val splitEnd = if (rawEnd < seg.endSample && samples != null && samples.size >= rawEnd) {
                        findLowestEnergySplit(samples, cursor, rawEnd)
                    } else {
                        rawEnd
                    }
                    windows.add(VoicedSampleSegment(cursor, splitEnd))
                    cursor = splitEnd
                }
            }
            return windows
        }

        /**
         * Seeks the lowest-energy 80 ms frame inside the final 2.5 s of a decode window so long
         * singing passages split on natural breaths/pauses instead of chopping a word in half.
         */
        private fun findLowestEnergySplit(samples: FloatArray, start: Int, maxEnd: Int): Int {
            val span = maxEnd - start
            val searchLen = min(SPLIT_SEARCH_TAIL_SAMPLES, span / 3)
            if (searchLen < TROUGH_FRAME_SAMPLES * 2) return maxEnd
            val searchFrom = maxEnd - searchLen
            var bestSplit = maxEnd
            var bestEnergy = Double.MAX_VALUE
            var pos = searchFrom
            while (pos + TROUGH_FRAME_SAMPLES <= maxEnd) {
                var energy = 0.0
                for (i in pos until pos + TROUGH_FRAME_SAMPLES) {
                    val s = samples[i]
                    if (s.isFinite()) energy += (s * s).toDouble()
                }
                if (energy < bestEnergy) {
                    bestEnergy = energy
                    bestSplit = pos + (TROUGH_FRAME_SAMPLES / 2)
                }
                pos += TROUGH_FRAME_SAMPLES / 2
            }
            return bestSplit.coerceIn(start + 1, maxEnd)
        }

        /**
         * Merges SentencePiece (`▁` prefix) or space-delimited CTC subword tokens + frame
         * timestamps into clean word-level [TimedAcousticToken]s.
         */
        fun mergeCtcTokensToWords(
            tokens: List<String>,
            timestamps: FloatArray,
            durations: FloatArray = FloatArray(0),
            audioDurationSec: Double,
        ): List<TimedAcousticToken> {
            if (tokens.isEmpty() || timestamps.isEmpty()) return emptyList()
            val count = min(tokens.size, timestamps.size)
            val words = mutableListOf<TimedAcousticToken>()
            val currentText = StringBuilder()
            var wordStartSec = 0.0
            var wordEndSec = 0.0

            fun flushWord() {
                val text = currentText.toString().trim()
                if (text.isNotEmpty()) {
                    val safeStart = max(0.0, wordStartSec)
                    val safeEnd = max(safeStart + 0.06, wordEndSec)
                    words.add(TimedAcousticToken(text = text, startSec = safeStart, endSec = safeEnd))
                }
                currentText.setLength(0)
            }

            for (i in 0 until count) {
                val raw = SENSEVOICE_TAG_REGEX.replace(tokens[i], "")
                if (raw.isEmpty() || (raw.startsWith("<") && raw.endsWith(">"))) continue
                val tSec = timestamps[i].toDouble()
                if (!tSec.isFinite() || tSec < 0.0) {
                    flushWord()
                    continue
                }
                val durSec = if (i < durations.size && durations[i].isFinite() && durations[i] > 0f) {
                    durations[i].toDouble()
                } else if (i + 1 < count && timestamps[i + 1].isFinite() && timestamps[i + 1] > timestamps[i]) {
                    (timestamps[i + 1] - timestamps[i]).toDouble().coerceAtMost(0.6)
                } else {
                    0.12
                }

                val hasLeadingBoundary = raw.startsWith("\u2581") || raw.startsWith(" ")
                val hasTrailingBoundary = raw.endsWith("\u2581") || raw.endsWith(" ")
                val cleanedPiece = raw.replace('\u2581', ' ').trim()
                if (cleanedPiece.isEmpty()) {
                    flushWord()
                    continue
                }
                if (hasLeadingBoundary && currentText.isNotEmpty()) {
                    flushWord()
                }
                if (currentText.isEmpty()) {
                    wordStartSec = tSec
                }
                currentText.append(cleanedPiece)
                val rawEnd = tSec + durSec
                wordEndSec = if (audioDurationSec > 0.0) min(audioDurationSec, rawEnd) else rawEnd
                if (hasTrailingBoundary) {
                    flushWord()
                }
            }
            flushWord()
            return words
        }

        private fun fallbackSplitFullText(text: String, audioDurationSec: Double): List<TimedAcousticToken> {
            val sanitized = SENSEVOICE_TAG_REGEX.replace(text, " ").replace('\u2581', ' ')
            val parts = sanitized.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (parts.isEmpty()) return emptyList()
            val total = max(audioDurationSec, parts.size * 0.15)
            val step = total / parts.size
            return parts.mapIndexed { idx, w ->
                TimedAcousticToken(
                    text = w,
                    startSec = idx * step,
                    endSec = (idx + 1) * step,
                )
            }
        }
    }
}
