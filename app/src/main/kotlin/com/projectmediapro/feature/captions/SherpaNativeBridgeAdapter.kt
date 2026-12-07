package com.projectmediapro.feature.captions

import java.io.File

enum class SherpaAsrModelKind {
    OMNILINGUAL_CTC,
    SENSE_VOICE,
    ZIPFORMER_CTC,
}

/**
 * Clean backend contract decoupling LyricsIsolationAndAlignEngine from concrete sherpa-onnx
 * JNI/Kotlin binding signatures so unit tests and future sherpa-onnx upgrades remain isolated.
 */
interface SherpaBackend {
    fun isNativeRuntimeAvailable(): Boolean

    suspend fun separateVocals(
        stereo: StereoAudioBuffer,
        spleeterModelDir: File,
    ): StereoAudioBuffer?

    suspend fun detectVoicedSegments(
        mono16k: FloatArray,
        sileroVadFile: File,
    ): List<VoicedSampleSegment>?

    suspend fun forceAlignEnglish(
        mono16k: FloatArray,
        cleanedText: String,
        mfaModelDir: File,
    ): List<TimedAcousticToken>?

    suspend fun transcribeOffline(
        mono16k: FloatArray,
        modelDir: File,
        modelKind: SherpaAsrModelKind,
    ): List<TimedAcousticToken>?
}

/**
 * Compile-safe runtime bridge to sherpa-onnx-2.0.2.aar.
 * Validates native library & model presence safely while returning null until Chunk 1 CI's
 * sherpa-onnx-api-surface.txt confirms the exact compiled Kotlin signatures for direct wiring.
 */
class ReflectiveSherpaBackend : SherpaBackend {

    private val nativeLoaded: Boolean by lazy {
        try {
            System.loadLibrary("sherpa-onnx-jni")
            true
        } catch (_: Throwable) {
            false
        }
    }

    override fun isNativeRuntimeAvailable(): Boolean = nativeLoaded

    override suspend fun separateVocals(
        stereo: StereoAudioBuffer,
        spleeterModelDir: File,
    ): StereoAudioBuffer? {
        val vocalsModel = File(spleeterModelDir, "vocals.fp16.onnx")
        val accompModel = File(spleeterModelDir, "accompaniment.fp16.onnx")
        if (!vocalsModel.isFile || !accompModel.isFile || stereo.isEmpty || !nativeLoaded) return null
        if (probeClass("com.k2fsa.sherpa.onnx.OfflineSourceSeparation") == null) return null
        // Pending direct typed wiring once Chunk 1 CI emits sherpa-onnx-api-surface.txt.
        return null
    }

    override suspend fun detectVoicedSegments(
        mono16k: FloatArray,
        sileroVadFile: File,
    ): List<VoicedSampleSegment>? {
        if (!sileroVadFile.isFile || mono16k.isEmpty() || !nativeLoaded) return null
        if (probeClass("com.k2fsa.sherpa.onnx.Vad") == null) return null
        // Pending direct typed wiring once Chunk 1 CI emits sherpa-onnx-api-surface.txt.
        return null
    }

    override suspend fun forceAlignEnglish(
        mono16k: FloatArray,
        cleanedText: String,
        mfaModelDir: File,
    ): List<TimedAcousticToken>? {
        val metaFile = File(mfaModelDir, "meta.json")
        val lexiconFile = File(mfaModelDir, "lexicon.txt")
        if (!metaFile.isFile || !lexiconFile.isFile || mono16k.isEmpty() || cleanedText.isBlank() || !nativeLoaded) {
            return null
        }
        val alignClass = probeClass("com.k2fsa.sherpa.onnx.OfflineForcedAligner")
            ?: probeClass("com.k2fsa.sherpa.onnx.ForcedAligner")
            ?: probeClass("com.k2fsa.sherpa.onnx.ForcedAlignment")
        if (alignClass == null) return null
        // Pending direct typed wiring once Chunk 1 CI emits sherpa-onnx-api-surface.txt.
        return null
    }

    override suspend fun transcribeOffline(
        mono16k: FloatArray,
        modelDir: File,
        modelKind: SherpaAsrModelKind,
    ): List<TimedAcousticToken>? {
        val tokensFile = File(modelDir, "tokens.txt")
        if (!tokensFile.isFile || mono16k.isEmpty() || !nativeLoaded) return null
        if (probeClass("com.k2fsa.sherpa.onnx.OfflineRecognizer") == null) return null
        // Pending direct typed wiring once Chunk 1 CI emits sherpa-onnx-api-surface.txt.
        return null
    }

    private fun probeClass(fqcn: String): Class<*>? = try {
        Class.forName(fqcn, false, ReflectiveSherpaBackend::class.java.classLoader)
    } catch (_: Throwable) {
        null
    }
}
