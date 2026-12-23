package com.projectmediapro.feature.captions

import com.projectmediapro.app.data.AtomicFileStore
import com.projectmediapro.app.playback.dsp.NeuralVoiceDenoiserRegistry
import com.projectmediapro.app.playback.effects.AutoCutoutRegistry
import com.projectmediapro.app.playback.effects.DepthBlurRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

enum class OnnxModelVariant(
    val id: String,
    val shortLabel: String,
    val displayName: String,
    val roleLabel: String,
    val approxSizeMb: Double,
    val downloadUrl: String,
    val isTarBz2: Boolean,
    val expectedArchiveBytes: Long,
    val maxAllowedBytes: Long,
    val requiredMarkerFile: String,
    val expectedSha256: String,
) {
    PARAKEET_TDT_V2_EN(
        id = "parakeet-tdt-0.6b-v2-en-int8",
        shortLabel = "Parakeet EN · 460 MB",
        displayName = "NVIDIA Parakeet TDT 0.6B v2 Int8 (Best English)",
        roleLabel = "Highest-accuracy English lyrics & speech with punctuation & word sync (~650 MB on disk, CC-BY-4.0 by NVIDIA)",
        approxSizeMb = 460.0,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8.tar.bz2",
        isTarBz2 = true,
        expectedArchiveBytes = 482_440_461L,
        maxAllowedBytes = 700_000_000L,
        requiredMarkerFile = "tokens.txt",
        expectedSha256 = "6fc4426b54aa549a0019b8a75b8dea59164e71790a37ac56a045ad57f915f714",
    ),
    SENSE_VOICE_SMALL_INT8(
        id = "sense-voice-zh-en-ja-ko-yue-int8",
        shortLabel = "SenseVoice 5-Lang · 156 MB",
        displayName = "SenseVoice Small Int8 (Fast Multilingual)",
        roleLabel = "Lightweight offline speech & lyrics for EN, ZH, JA, KO & Cantonese with punctuation (~230 MB on disk, Apache-2.0)",
        approxSizeMb = 155.5,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2",
        isTarBz2 = true,
        expectedArchiveBytes = 163_002_883L,
        maxAllowedBytes = 250_000_000L,
        requiredMarkerFile = "tokens.txt",
        expectedSha256 = "7d1efa2138a65b0b488df37f8b89e3d91a60676e416f515b952358d83dfd347e",
    ),
    SILERO_VAD(
        id = "silero-vad",
        shortLabel = "Silero VAD · 1 MB",
        displayName = "Silero VAD (Solo Masking)",
        roleLabel = "Mutes guitar/piano solos without timestamp drift",
        approxSizeMb = 0.6,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
        isTarBz2 = false,
        expectedArchiveBytes = 643_854L,
        maxAllowedBytes = 10_000_000L,
        requiredMarkerFile = "silero_vad.onnx",
        expectedSha256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6",
    ),
    OMNILINGUAL_300M(
        id = "omnilingual-300m-ctc-int8",
        shortLabel = "Omnilingual 1600+ · 279 MB",
        displayName = "Omnilingual ASR 300M CTC (1,600+ Languages)",
        roleLabel = "1,600+ languages (Hindi, Bengali, K-Pop; use Parakeet EN or Paste Lyrics for English songs)",
        approxSizeMb = 279.0,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-int8-2025-11-12.tar.bz2",
        isTarBz2 = true,
        expectedArchiveBytes = 292_571_207L,
        maxAllowedBytes = 550_000_000L,
        requiredMarkerFile = "tokens.txt",
        expectedSha256 = "cdcd0559c7c73efed54209a926e321afc914d046c5fdbf3665f00dc78180e5ed",
    ),
    SPLEETER_2STEM_FP16(
        id = "spleeter-2stems-fp16",
        shortLabel = "Spleeter Vocals · 34 MB",
        displayName = "Spleeter 2-Stem FP16 (Fast Vocal Isolator)",
        roleLabel = "Fast vocal isolation (~1 min) before Parakeet; keeps full song in edit & export",
        approxSizeMb = 33.6,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models/sherpa-onnx-spleeter-2stems-fp16.tar.bz2",
        isTarBz2 = true,
        expectedArchiveBytes = 35_271_738L,
        maxAllowedBytes = 90_000_000L,
        requiredMarkerFile = "vocals.fp16.onnx",
        expectedSha256 = "d54561979bd2e08a51e7dbd99ac36bb47564e089eefd403636dbca93e811bba2",
    ),
    UVR_MDXNET_9482(
        id = "uvr-mdxnet-9482",
        shortLabel = "UVR Vocals · 28 MB",
        displayName = "UVR MDX-Net 9482 (Studio Vocal Isolator)",
        roleLabel = "Cleaner vocals on dense songs (~5–10 min on phone CPU); keeps full song in edit & export",
        approxSizeMb = 28.3,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models/UVR_MDXNET_9482.onnx",
        isTarBz2 = false,
        expectedArchiveBytes = 29_704_738L,
        maxAllowedBytes = 40_000_000L,
        requiredMarkerFile = "UVR_MDXNET_9482.onnx",
        expectedSha256 = "9d78f8566fa8198065214ab628be1de966a500c57786695aa4b13e2b27a7727d",
    ),
    GTCRN_VOICE_DENOISE(
        id = "gtcrn-voice-denoise",
        shortLabel = "GTCRN Denoise · 0.5 MB",
        displayName = "GTCRN Neural Voice Denoiser (Ultra-Light)",
        roleLabel = "Real-time 16 kHz neural speech denoising (~0.5 MB) for Offline Voice Denoise in Preview & Export",
        approxSizeMb = 0.5,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/gtcrn_simple.onnx",
        isTarBz2 = false,
        expectedArchiveBytes = 535_638L,
        maxAllowedBytes = 5_000_000L,
        requiredMarkerFile = "gtcrn_simple.onnx",
        expectedSha256 = "e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534",
    ),
    U2NETP_AUTO_CUTOUT(
        id = "u2netp-auto-cutout",
        shortLabel = "U-2-Netp Cutout · 4.5 MB",
        displayName = "U-2-Netp AI Auto Cutout (Subject Removal)",
        roleLabel = "Offline salient subject background removal (~4.5 MB, Apache-2.0 via ailia-models) for Preview & Export",
        approxSizeMb = 4.5,
        downloadUrl = "https://storage.googleapis.com/ailia-models/u2net/u2netp_opset11.onnx",
        isTarBz2 = false,
        expectedArchiveBytes = 4_674_209L,
        maxAllowedBytes = 15_000_000L,
        requiredMarkerFile = "u2netp_opset11.onnx",
        expectedSha256 = "cd1bbe900281f5eca0994d5906f1908d30ecdd3be160ddfe3e69eb3be752454b",
    ),
    DEPTH_ANYTHING_V2_SMALL(
        id = "depth-anything-v2-small",
        shortLabel = "Depth Anything V2 · 95 MB",
        displayName = "Depth Anything V2 Small (Depth Blur & Parallax)",
        roleLabel = "Offline monocular depth estimation (~95 MB, Apache-2.0 via ailia-models) for Cinematic Depth Blur & 2.5D Parallax",
        approxSizeMb = 94.5,
        downloadUrl = "https://storage.googleapis.com/ailia-models/depth_anything_v2/depth_anything_v2_depth_anything_v2_vits.onnx",
        isTarBz2 = false,
        expectedArchiveBytes = 99_092_268L,
        maxAllowedBytes = 130_000_000L,
        requiredMarkerFile = "depth_anything_v2_vits.onnx",
        expectedSha256 = "46c4e8eeda3a27f34701831b6a2ec7753d7b38779b215acb5633424703deed8f",
    ),
}

sealed interface OnnxModelState {
    data object NotInstalled : OnnxModelState
    data class Downloading(val percent: Int, val stageLabel: String = "Downloading") : OnnxModelState
    data class Installed(
        val sizeBytes: Long,
        val sha256Prefix: String,
        val pinnedShaVerified: Boolean = false,
    ) : OnnxModelState
    data class Error(val detail: String) : OnnxModelState
}

/**
 * Hardened HTTPS-only on-demand model manager for sherpa-onnx Lyrics Mode models.
 * - Enforces HTTPS-only redirects (max 5 hops, rejects HTTP downgrades).
 * - Guards download/delete with a Mutex and cancels active Jobs before disconnecting sockets.
 * - Enforces both compressed and uncompressed tar/bzip2 bomb caps + zip-slip protection.
 * - Computes streaming SHA-256 (verifying against pinned [OnnxModelVariant.expectedSha256] when set)
 *   and promotes directories with backup/rollback so an existing model is never lost on error.
 */
class OnnxModelManager(
    private val modelsDirectory: File,
    private val connectionFactory: (String) -> HttpURLConnection = { url ->
        URL(url).openConnection() as HttpURLConnection
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val expectedSha256Provider: (OnnxModelVariant) -> String? = { it.expectedSha256 },
) {
    private val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val operationMutex = Mutex()
    private val activeConnection = AtomicReference<HttpURLConnection?>(null)
    @Volatile
    private var activeDownloadJob: Job? = null

    private val _selectedVariant = MutableStateFlow(OnnxModelVariant.PARAKEET_TDT_V2_EN)
    val selectedVariant: StateFlow<OnnxModelVariant> = _selectedVariant.asStateFlow()

    private val _installedVariants = MutableStateFlow<Set<OnnxModelVariant>>(emptySet())
    val installedVariants: StateFlow<Set<OnnxModelVariant>> = _installedVariants.asStateFlow()

    private val _state = MutableStateFlow<OnnxModelState>(OnnxModelState.NotInstalled)
    val state: StateFlow<OnnxModelState> = _state.asStateFlow()

    private val _preferredVocalIsolator = MutableStateFlow(OnnxModelVariant.SPLEETER_2STEM_FP16)
    val preferredVocalIsolator: StateFlow<OnnxModelVariant> = _preferredVocalIsolator.asStateFlow()

    private val _studioVocalPassEnabled = MutableStateFlow(false)
    val studioVocalPassEnabled: StateFlow<Boolean> = _studioVocalPassEnabled.asStateFlow()

    fun selectVariant(variant: OnnxModelVariant) {
        if (_state.value is OnnxModelState.Downloading) return
        _selectedVariant.value = variant
        if (variant == OnnxModelVariant.SPLEETER_2STEM_FP16 || variant == OnnxModelVariant.UVR_MDXNET_9482) {
            _preferredVocalIsolator.value = variant
            ioScope.launch { persistPreferredVocalIsolator(variant) }
        }
        refreshStateAsync()
    }

    fun refreshStateAsync() {
        ioScope.launch {
            refreshStateSync()
        }
    }

    fun refreshState() {
        refreshStateSync()
    }

    fun setPreferredVocalIsolator(variant: OnnxModelVariant) {
        if (variant != OnnxModelVariant.SPLEETER_2STEM_FP16 && variant != OnnxModelVariant.UVR_MDXNET_9482) return
        _preferredVocalIsolator.value = variant
        ioScope.launch { persistPreferredVocalIsolator(variant) }
    }

    fun setStudioVocalPassEnabled(enabled: Boolean) {
        _studioVocalPassEnabled.value = enabled
        ioScope.launch { persistStudioVocalPassEnabled(enabled) }
    }

    private fun refreshStateSync() {
        val installed = OnnxModelVariant.entries.filter { isInstalled(it) }.toSet()
        _installedVariants.value = installed
        NeuralVoiceDenoiserRegistry.setModelFile(resolveVoiceDenoiseModelFile())
        AutoCutoutRegistry.setModelFile(resolveAutoCutoutModelFile())
        DepthBlurRegistry.setModelFile(resolveDepthBlurModelFile())
        _preferredVocalIsolator.value = readPreferredVocalIsolator()
        _studioVocalPassEnabled.value = readStudioVocalPassEnabled()
        val current = _selectedVariant.value
        if (_state.value !is OnnxModelState.Downloading) {
            _state.value = if (current in installed) {
                val dir = variantDir(current)
                val bytes = computeDirSize(dir)
                val sha = readRecordedSha256(dir)
                val expectedSha = expectedSha256Provider(current)?.trim()
                val pinnedVerified = expectedSha != null &&
                    SHA256_REGEX.matches(expectedSha) &&
                    sha.equals(expectedSha, ignoreCase = true)
                OnnxModelState.Installed(
                    sizeBytes = bytes,
                    sha256Prefix = sha.take(12),
                    pinnedShaVerified = pinnedVerified,
                )
            } else {
                OnnxModelState.NotInstalled
            }
        }
    }

    fun isInstalled(variant: OnnxModelVariant): Boolean {
        val dir = variantDir(variant)
        if (!dir.isDirectory) return false
        val marker = findMarkerFile(dir, variant.requiredMarkerFile) ?: return false
        return when (variant) {
            OnnxModelVariant.PARAKEET_TDT_V2_EN -> hasParakeetTransducerFiles(marker.parentFile)
            OnnxModelVariant.OMNILINGUAL_300M,
            OnnxModelVariant.SENSE_VOICE_SMALL_INT8 -> hasNonEmptyOnnxModel(marker.parentFile)
            OnnxModelVariant.SPLEETER_2STEM_FP16 -> hasSpleeterFiles(marker.parentFile)
            OnnxModelVariant.UVR_MDXNET_9482,
            OnnxModelVariant.GTCRN_VOICE_DENOISE,
            OnnxModelVariant.U2NETP_AUTO_CUTOUT,
            OnnxModelVariant.DEPTH_ANYTHING_V2_SMALL -> marker.isFile && marker.length() > 0L
            else -> true
        }
    }

    fun resolveModelPaths(): SherpaModelPaths {
        val spleeterDir = findMarkerFile(variantDir(OnnxModelVariant.SPLEETER_2STEM_FP16), OnnxModelVariant.SPLEETER_2STEM_FP16.requiredMarkerFile)?.parentFile
            ?.takeIf { hasSpleeterFiles(it) }
        val uvrModelFile = findMarkerFile(variantDir(OnnxModelVariant.UVR_MDXNET_9482), OnnxModelVariant.UVR_MDXNET_9482.requiredMarkerFile)
            ?.takeIf { it.isFile && it.length() > 0L }
        val vadFile = findMarkerFile(variantDir(OnnxModelVariant.SILERO_VAD), OnnxModelVariant.SILERO_VAD.requiredMarkerFile)
            ?.takeIf { it.isFile && it.length() > 0L }
        val omniDir = findMarkerFile(variantDir(OnnxModelVariant.OMNILINGUAL_300M), OnnxModelVariant.OMNILINGUAL_300M.requiredMarkerFile)?.parentFile
            ?.takeIf { hasNonEmptyOnnxModel(it) }
        val parakeetDir = findMarkerFile(variantDir(OnnxModelVariant.PARAKEET_TDT_V2_EN), OnnxModelVariant.PARAKEET_TDT_V2_EN.requiredMarkerFile)?.parentFile
            ?.takeIf { hasParakeetTransducerFiles(it) }
        val senseVoiceDir = findMarkerFile(variantDir(OnnxModelVariant.SENSE_VOICE_SMALL_INT8), OnnxModelVariant.SENSE_VOICE_SMALL_INT8.requiredMarkerFile)?.parentFile
            ?.takeIf { hasNonEmptyOnnxModel(it) }
        val gtcrnFile = resolveVoiceDenoiseModelFile()
        return SherpaModelPaths(
            spleeterDir = spleeterDir,
            uvrModelFile = uvrModelFile,
            preferUvrVocalIsolation = readPreferredVocalIsolator() == OnnxModelVariant.UVR_MDXNET_9482,
            enableStudioVocalPass = readStudioVocalPassEnabled(),
            sileroVadFile = vadFile,
            omnilingualDir = omniDir,
            parakeetEnDir = parakeetDir,
            senseVoiceDir = senseVoiceDir,
            gtcrnDenoiseFile = gtcrnFile,
        )
    }

    fun resolveVoiceDenoiseModelFile(): File? =
        findMarkerFile(
            variantDir(OnnxModelVariant.GTCRN_VOICE_DENOISE),
            OnnxModelVariant.GTCRN_VOICE_DENOISE.requiredMarkerFile,
        )?.takeIf { it.isFile && it.length() > 0L }

    fun resolveAutoCutoutModelFile(): File? =
        findMarkerFile(
            variantDir(OnnxModelVariant.U2NETP_AUTO_CUTOUT),
            OnnxModelVariant.U2NETP_AUTO_CUTOUT.requiredMarkerFile,
        )?.takeIf { it.isFile && it.length() > 0L }

    fun resolveDepthBlurModelFile(): File? =
        findMarkerFile(
            variantDir(OnnxModelVariant.DEPTH_ANYTHING_V2_SMALL),
            OnnxModelVariant.DEPTH_ANYTHING_V2_SMALL.requiredMarkerFile,
        )?.takeIf { it.isFile && it.length() > 0L }

    fun cancelActiveDownload() {
        activeDownloadJob?.cancel()
        val conn = activeConnection.getAndSet(null)
        if (conn != null) {
            ioScope.launch { runCatching { conn.disconnect() } }
        }
    }

    suspend fun deleteModelAwait(variant: OnnxModelVariant) = withContext(ioDispatcher) {
        val job = activeDownloadJob
        if (job != null && job.isActive) {
            cancelActiveDownload()
            job.join()
        }
        operationMutex.withLock {
            SherpaNativeLock.withModelMutationLock {
                if (variant == OnnxModelVariant.GTCRN_VOICE_DENOISE) {
                    NeuralVoiceDenoiserRegistry.setModelFile(null)
                }
                if (variant == OnnxModelVariant.U2NETP_AUTO_CUTOUT) {
                    AutoCutoutRegistry.setModelFile(null)
                }
                if (variant == OnnxModelVariant.DEPTH_ANYTHING_V2_SMALL) {
                    DepthBlurRegistry.setModelFile(null)
                }
                variantDir(variant).deleteRecursively()
                cleanupOrphanedDirs(variant.id)
            }
            refreshStateSync()
        }
    }

    suspend fun downloadModel(variant: OnnxModelVariant) = withContext(ioDispatcher) {
        operationMutex.withLock {
            if (!variant.downloadUrl.startsWith("https://", ignoreCase = true)) {
                _state.value = OnnxModelState.Error("Blocked non-HTTPS model URL.")
                return@withLock
            }
            val expectedSha = expectedSha256Provider(variant)?.trim()
            if (expectedSha == null || !SHA256_REGEX.matches(expectedSha)) {
                _state.value = OnnxModelState.Error("Missing or invalid pinned SHA-256 for ${variant.id}.")
                return@withLock
            }
            _selectedVariant.value = variant
            activeDownloadJob = currentCoroutineContext()[Job]
            modelsDirectory.mkdirs()
            cleanupOrphanedDirs(variant.id)
            val stagingDir = File(modelsDirectory, "${variant.id}.staging.${UUID.randomUUID()}")
            stagingDir.mkdirs()
            var connection: HttpURLConnection? = null
            try {
                _state.value = OnnxModelState.Downloading(0, "Connecting")
                connection = openHttpsFollowingRedirects(variant.downloadUrl)
                val contentLength = connection.contentLengthLong
                if (contentLength > variant.maxAllowedBytes) {
                    throw IllegalStateException("Model exceeds maximum allowed size (${variant.maxAllowedBytes} bytes).")
                }
                val totalBytes = if (contentLength > 0L) contentLength else variant.expectedArchiveBytes
                val digest = MessageDigest.getInstance("SHA-256")

                val archiveFile = if (variant.isTarBz2) {
                    File(stagingDir, "${variant.id}.download.tar.bz2")
                } else {
                    File(stagingDir, variant.requiredMarkerFile)
                }
                copyDirectFileStream(
                    rawStream = connection.inputStream,
                    digest = digest,
                    totalBytes = totalBytes,
                    maxAllowedBytes = variant.maxAllowedBytes,
                    targetFile = archiveFile,
                )
                val shaHex = digest.digest().joinToString("") { "%02x".format(Locale.US, it) }
                if (!shaHex.equals(expectedSha, ignoreCase = true)) {
                    throw SecurityException("SHA-256 verification failed for ${variant.id}.")
                }

                if (variant.isTarBz2) {
                    _state.value = OnnxModelState.Downloading(0, "Extracting")
                    val archiveBytes = archiveFile.length().coerceAtLeast(1L)
                    archiveFile.inputStream().use { verifiedIn ->
                        extractVerifiedTarBz2Stream(
                            rawStream = verifiedIn,
                            totalCompressedBytes = archiveBytes,
                            maxExtractedBytes = variant.maxAllowedBytes * 3L,
                            targetDir = stagingDir,
                            onProgress = { pct ->
                                _state.value = OnnxModelState.Downloading(pct, "Extracting")
                            },
                        )
                    }
                    runCatching { archiveFile.delete() }
                }

                val markerFile = findMarkerFile(stagingDir, variant.requiredMarkerFile)
                    ?: throw IllegalStateException("Downloaded archive missing expected ${variant.requiredMarkerFile}.")
                if (variant == OnnxModelVariant.PARAKEET_TDT_V2_EN &&
                    !hasParakeetTransducerFiles(markerFile.parentFile)
                ) {
                    throw IllegalStateException("Downloaded archive missing Parakeet encoder, decoder, or joiner ONNX files.")
                }
                if ((variant == OnnxModelVariant.OMNILINGUAL_300M ||
                        variant == OnnxModelVariant.SENSE_VOICE_SMALL_INT8) &&
                    !hasNonEmptyOnnxModel(markerFile.parentFile)
                ) {
                    throw IllegalStateException("Downloaded archive missing expected ONNX model file.")
                }
                if (variant == OnnxModelVariant.SPLEETER_2STEM_FP16 &&
                    !hasSpleeterFiles(markerFile.parentFile)
                ) {
                    throw IllegalStateException("Downloaded archive missing Spleeter vocals or accompaniment ONNX files.")
                }
                AtomicFileStore.writeUtf8Atomically(
                    directory = stagingDir,
                    targetFile = File(stagingDir, SHA256_MARKER),
                    tempPrefix = "sha256",
                    content = shaHex,
                    failureMessage = "Failed to write verified SHA-256 marker for ${variant.id}",
                )

                val finalDir = variantDir(variant)
                SherpaNativeLock.withModelMutationLock {
                    promoteWithRollback(stagingDir = stagingDir, finalDir = finalDir)
                }
                _state.value = OnnxModelState.Installed(
                    sizeBytes = computeDirSize(finalDir),
                    sha256Prefix = shaHex.take(12),
                    pinnedShaVerified = true,
                )
                refreshStateSync()
            } catch (cancelled: CancellationException) {
                _state.value = OnnxModelState.NotInstalled
                refreshStateSync()
                throw cancelled
            } catch (e: Exception) {
                if (!currentCoroutineContext().isActive) {
                    _state.value = OnnxModelState.NotInstalled
                    refreshStateSync()
                    throw CancellationException("Download cancelled")
                }
                _state.value = OnnxModelState.Error(toUserSafeError(e))
            } finally {
                if (stagingDir.exists()) runCatching { stagingDir.deleteRecursively() }
                activeDownloadJob = null
                activeConnection.set(null)
                connection?.disconnect()
            }
        }
    }

    private fun promoteWithRollback(stagingDir: File, finalDir: File) {
        val backupDir = File(modelsDirectory, "${finalDir.name}.backup.${UUID.randomUUID()}")
        val hadExisting = finalDir.exists()
        if (hadExisting && !finalDir.renameTo(backupDir)) {
            throw IllegalStateException("Could not back up existing model directory.")
        }
        val promoted = stagingDir.renameTo(finalDir) || try {
            stagingDir.copyRecursively(finalDir, overwrite = true)
            stagingDir.deleteRecursively()
            true
        } catch (_: Exception) {
            false
        }
        if (promoted) {
            if (backupDir.exists()) backupDir.deleteRecursively()
        } else {
            finalDir.deleteRecursively()
            if (hadExisting && backupDir.exists()) {
                if (!backupDir.renameTo(finalDir)) {
                    val copiedBack = runCatching {
                        backupDir.copyRecursively(finalDir, overwrite = true)
                    }.getOrDefault(false)
                    if (copiedBack) {
                        runCatching { backupDir.deleteRecursively() }
                    }
                }
            }
            throw IllegalStateException("Could not promote model directory.")
        }
    }

    private suspend fun openHttpsFollowingRedirects(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            currentCoroutineContext().ensureActive()
            if (!currentUrl.startsWith("https://", ignoreCase = true)) {
                throw SecurityException("Rejected non-HTTPS redirect: $currentUrl")
            }
            val conn = connectionFactory(currentUrl)
            activeConnection.set(conn)
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 20_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", "ProjectMediaPro/1.0")
            val code = try {
                conn.responseCode
            } catch (e: Exception) {
                activeConnection.compareAndSet(conn, null)
                conn.disconnect()
                throw e
            }
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308
            ) {
                val location = conn.getHeaderField("Location")
                activeConnection.compareAndSet(conn, null)
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect missing Location header.")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
                continue
            }
            if (code !in 200..299) {
                activeConnection.compareAndSet(conn, null)
                conn.disconnect()
                throw IllegalStateException("Server returned HTTP $code.")
            }
            return conn
        }
        throw IllegalStateException("Too many redirects while fetching model.")
    }

    private suspend fun copyDirectFileStream(
        rawStream: InputStream,
        digest: MessageDigest,
        totalBytes: Long,
        maxAllowedBytes: Long,
        targetFile: File,
    ) {
        val buf = ByteArray(16_384)
        var downloaded = 0L
        var lastPct = -1
        DigestInputStream(rawStream, digest).use { input ->
            FileOutputStream(targetFile).use { output ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buf)
                    if (read < 0) break
                    downloaded += read
                    if (downloaded > maxAllowedBytes) {
                        throw SecurityException("Download exceeded max allowed bytes.")
                    }
                    output.write(buf, 0, read)
                    val pct = ((downloaded * 100L) / totalBytes.coerceAtLeast(1L)).toInt().coerceIn(0, 99)
                    if (pct != lastPct) {
                        lastPct = pct
                        _state.value = OnnxModelState.Downloading(pct, "Downloading")
                    }
                }
                output.flush()
                output.fd.sync()
            }
        }
    }

    internal suspend fun extractVerifiedTarBz2Stream(
        rawStream: InputStream,
        totalCompressedBytes: Long,
        maxExtractedBytes: Long,
        targetDir: File,
        onProgress: (Int) -> Unit = {},
    ) {
        val canonicalTarget = targetDir.canonicalFile
        val copyBuf = ByteArray(16_384)
        var totalExtracted = 0L
        var entryCount = 0
        val countingIn = CountingInputStream(
            delegate = rawStream,
            totalBytes = totalCompressedBytes,
            onPercentChanged = onProgress,
        )
        BufferedInputStream(countingIn).use { bufferedIn ->
            BZip2CompressorInputStream(bufferedIn, true).use { bzIn ->
                TarArchiveInputStream(bzIn).use { tarIn ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val entry = tarIn.nextEntry ?: break
                        entryCount++
                        if (entryCount > MAX_TAR_ENTRIES) {
                            throw SecurityException("Archive exceeded max allowed entry count ($MAX_TAR_ENTRIES).")
                        }
                        val dest = File(canonicalTarget, entry.name).canonicalFile
                        if (!dest.path.startsWith(canonicalTarget.path + File.separator) && dest != canonicalTarget) {
                            throw SecurityException("Blocked unsafe archive path: ${entry.name}")
                        }
                        if (entry.isDirectory) {
                            dest.mkdirs()
                        } else if (entry.isFile) {
                            dest.parentFile?.mkdirs()
                            FileOutputStream(dest).use { out ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val n = tarIn.read(copyBuf)
                                    if (n < 0) break
                                    totalExtracted += n
                                    if (totalExtracted > maxExtractedBytes) {
                                        throw SecurityException("Archive exceeded max allowed extracted size.")
                                    }
                                    out.write(copyBuf, 0, n)
                                }
                                out.flush()
                                out.fd.sync()
                            }
                        }
                    }
                    // NOTE: no post-tar "trailing drain" here. The pinned SHA-256 is computed over
                    // the FULL downloaded archive before extraction starts, so draining trailing
                    // tar/bzip2 padding after the entry loop cannot extend coverage — it could
                    // only spuriously reject a valid pinned archive that carries >1 MiB of
                    // trailing padding. TarArchiveInputStream itself consumes well-formed
                    // padding, and `use { }` closes the streams.
                }
            }
        }
    }

    fun variantDir(variant: OnnxModelVariant): File = File(modelsDirectory, variant.id)

    private fun hasNonEmptyOnnxModel(dir: File?): Boolean {
        if (dir == null || !dir.isDirectory) return false
        val int8 = File(dir, "model.int8.onnx")
        if (int8.isFile && int8.length() > 0L) return true
        return dir.listFiles()?.any { it.isFile && it.name.endsWith(".onnx", ignoreCase = true) && it.length() > 0L } == true
    }

    private fun persistPreferredVocalIsolator(variant: OnnxModelVariant) {
        runCatching {
            modelsDirectory.mkdirs()
            AtomicFileStore.writeUtf8Atomically(
                directory = modelsDirectory,
                targetFile = File(modelsDirectory, PREFERRED_VOCAL_ISOLATOR_MARKER),
                tempPrefix = "vocal_pref",
                content = variant.id,
                failureMessage = "Failed to persist preferred vocal isolator",
            )
        }
    }

    private fun readPreferredVocalIsolator(): OnnxModelVariant {
        val marker = File(modelsDirectory, PREFERRED_VOCAL_ISOLATOR_MARKER)
        val savedId = runCatching { if (marker.isFile) marker.readText().trim() else null }.getOrNull()
        return when (savedId) {
            OnnxModelVariant.UVR_MDXNET_9482.id -> OnnxModelVariant.UVR_MDXNET_9482
            OnnxModelVariant.SPLEETER_2STEM_FP16.id -> OnnxModelVariant.SPLEETER_2STEM_FP16
            else -> if (_selectedVariant.value == OnnxModelVariant.UVR_MDXNET_9482) {
                OnnxModelVariant.UVR_MDXNET_9482
            } else {
                OnnxModelVariant.SPLEETER_2STEM_FP16
            }
        }
    }

    private fun persistStudioVocalPassEnabled(enabled: Boolean) {
        runCatching {
            modelsDirectory.mkdirs()
            AtomicFileStore.writeUtf8Atomically(
                directory = modelsDirectory,
                targetFile = File(modelsDirectory, STUDIO_VOCAL_PASS_MARKER),
                tempPrefix = "vocal_pass",
                content = if (enabled) "1" else "0",
                failureMessage = "Failed to persist studio vocal pass setting",
            )
        }
    }

    private fun readStudioVocalPassEnabled(): Boolean {
        val marker = File(modelsDirectory, STUDIO_VOCAL_PASS_MARKER)
        val raw = runCatching { if (marker.isFile) marker.readText().trim() else null }.getOrNull()
        return raw == "1" || raw.equals("true", ignoreCase = true)
    }

    private fun hasSpleeterFiles(dir: File?): Boolean {
        if (dir == null || !dir.isDirectory) return false
        val hasVocals = hasNonEmptyNamedFile(dir, "vocals.fp16.onnx", "vocals.onnx")
        val hasAccompaniment = hasNonEmptyNamedFile(dir, "accompaniment.fp16.onnx", "accompaniment.onnx")
        return hasVocals && hasAccompaniment
    }

    private fun hasParakeetTransducerFiles(dir: File?): Boolean {
        if (dir == null || !dir.isDirectory) return false
        val hasEncoder = hasNonEmptyNamedFile(dir, "encoder.int8.onnx", "encoder.onnx")
        val hasDecoder = hasNonEmptyNamedFile(dir, "decoder.int8.onnx", "decoder.onnx")
        val hasJoiner = hasNonEmptyNamedFile(dir, "joiner.int8.onnx", "joiner.onnx")
        return hasEncoder && hasDecoder && hasJoiner
    }

    private fun hasNonEmptyNamedFile(dir: File, primary: String, fallback: String): Boolean {
        val p = File(dir, primary)
        if (p.isFile && p.length() > 0L) return true
        val f = File(dir, fallback)
        return f.isFile && f.length() > 0L
    }

    private fun cleanupOrphanedDirs(variantIdPrefix: String) {
        if (!modelsDirectory.isDirectory) return
        val stagingPrefix = "$variantIdPrefix.staging."
        val backupPrefix = "$variantIdPrefix.backup."
        modelsDirectory.listFiles()?.forEach { child ->
            if (child.isDirectory && (child.name.startsWith(stagingPrefix) || child.name.startsWith(backupPrefix))) {
                child.deleteRecursively()
            }
        }
    }

    private fun toUserSafeError(e: Exception): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("ENOSPC", ignoreCase = true) || msg.contains("No space left", ignoreCase = true) ->
                "Not enough free storage space to install model."
            msg.startsWith("Model exceeds maximum allowed size") -> msg
            msg.startsWith("Server returned HTTP") -> msg
            msg.startsWith("Downloaded archive missing") -> msg
            msg.startsWith("SHA-256 verification failed") -> msg
            e is SecurityException -> "Model download blocked by security check."
            else -> "Model download failed. Check connection and free storage."
        }
    }

    private fun findMarkerFile(root: File, markerName: String): File? {
        if (!root.isDirectory) return null
        val direct = File(root, markerName)
        if (direct.isFile) return direct
        return root.listFiles()?.firstOrNull { child ->
            child.isDirectory && File(child, markerName).isFile
        }?.let { File(it, markerName) }
    }

    private fun computeDirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun readRecordedSha256(dir: File): String = try {
        File(dir, SHA256_MARKER).takeIf { it.isFile }?.readText()?.trim().orEmpty()
    } catch (_: Exception) {
        ""
    }

    internal class CountingInputStream(
        delegate: InputStream,
        totalBytes: Long,
        private val onPercentChanged: (Int) -> Unit = {},
    ) : FilterInputStream(delegate) {
        private val safeTotalBytes: Long = totalBytes.coerceAtLeast(1L)
        private var lastReportedPct: Int = -1
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val b = `in`.read()
            if (b >= 0) recordBytes(1L)
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = `in`.read(b, off, len)
            if (n > 0) recordBytes(n.toLong())
            return n
        }

        override fun skip(n: Long): Long {
            val skipped = `in`.skip(n)
            if (skipped > 0L) recordBytes(skipped)
            return skipped
        }

        override fun markSupported(): Boolean = false

        override fun mark(readlimit: Int) = Unit

        override fun reset() {
            throw java.io.IOException("mark/reset not supported")
        }

        private fun recordBytes(delta: Long) {
            bytesRead += delta
            val pct = ((bytesRead * 100L) / safeTotalBytes).coerceIn(0L, 99L).toInt()
            if (pct != lastReportedPct) {
                lastReportedPct = pct
                onPercentChanged(pct)
            }
        }
    }

    private companion object {
        const val MAX_REDIRECTS = 5
        const val MAX_TAR_ENTRIES = 2_000
        const val SHA256_MARKER = ".sha256"
        private const val PREFERRED_VOCAL_ISOLATOR_MARKER = ".preferred_vocal_isolator"
        private const val STUDIO_VOCAL_PASS_MARKER = ".studio_vocal_pass"
        val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
    }
}
