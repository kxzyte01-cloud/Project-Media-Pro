package com.projectmediapro.feature.captions


import com.projectmediapro.app.data.AtomicFileStore
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext


/**
 * Observable on-device Whisper model state. [Error] carries a specific, user-readable
 * [Error.detail] (the Settings UI caps it to two lines with ellipsis) instead of a
 * generic failure, preserving audit finding 7's specific error reasons.
 */
sealed interface WhisperModelState {
    data object NotInstalled : WhisperModelState
    data class Downloading(val percent: Int) : WhisperModelState
    data class Installed(val sizeBytes: Long) : WhisperModelState
    data class Error(val detail: String) : WhisperModelState
}


/**
 * Manages optional on-demand Whisper models inside app-private storage.
 *
 * Hardening contract (all ChatGPT audit findings):
 * - Downloads delegate to [WhisperModelDownloader], which enforces SHA-256 on every spec.
 * - [cancelActiveDownload] cancels the active download JOB first, then disconnects the
 *   live socket, so a blocked read unblocks into a clean cancellation (never "Socket closed").
 * - [deleteModelAwait] cancels AND joins any active download, requests a lock-free native
 *   abort, and only then unlinks files while holding the EXACT same native lock used by
 *   [WhisperNativeBridge] transcription — never a separate manager mutex.
 * - `active_model.txt` is written via fsync + atomic move ([AtomicFileStore]).
 * - [selectVariant] and [refreshState] dispatch all disk I/O onto [ioDispatcher] via
 *   [scope], so the Settings main thread never janks. Both return the launched [Job]
 *   so callers/tests can await completion deterministically.
 */
class WhisperModelManager(
    private val modelsDirectory: File,
    private val customSpec: WhisperDownloadSpec? = null,
    connectionFactory: ((String) -> HttpURLConnection)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val downloadMutex = Mutex()
    private val stateMutex = Mutex()


    @Volatile
    private var activeDownloadJob: Job? = null


    @Volatile
    private var activeConnection: HttpURLConnection? = null


    private val downloader = WhisperModelDownloader(
        connectionFactory = connectionFactory ?: { url ->
            URL(url).openConnection() as HttpURLConnection
        },
        publishConnection = { connection -> activeConnection = connection },
        ioDispatcher = ioDispatcher,
    )


    private val _selectedVariant = MutableStateFlow(WhisperModelVariant.TINY)
    val selectedVariant: StateFlow<WhisperModelVariant> = _selectedVariant.asStateFlow()


    private val _installedVariants = MutableStateFlow<Set<WhisperModelVariant>>(emptySet())
    val installedVariants: StateFlow<Set<WhisperModelVariant>> = _installedVariants.asStateFlow()


    private val _state = MutableStateFlow<WhisperModelState>(WhisperModelState.NotInstalled)
    val state: StateFlow<WhisperModelState> = _state.asStateFlow()


    fun modelFile(variant: WhisperModelVariant = _selectedVariant.value): File =
        File(modelsDirectory, variant.fileName)


    fun isInstalled(variant: WhisperModelVariant): Boolean {
        val file = modelFile(variant)
        return file.isFile &&
            file.length() >= specFor(variant).minValidBytes &&
            hasValidGgmlModelHeader(file)
    }


    /**
     * Returns the selected model file if installed, else the highest-accuracy installed
     * fallback. Called only from background transcription contexts — never the main thread.
     */
    fun installedModelFileOrNull(): File? {
        val active = _selectedVariant.value
        if (isInstalled(active)) return modelFile(active)
        return FALLBACK_ORDER.firstOrNull { isInstalled(it) }?.let { modelFile(it) }
    }


    /** Off-main variant selection; returns the launched [Job] for deterministic awaiting. */
    fun selectVariant(variant: WhisperModelVariant): Job = scope.launch {
        stateMutex.withLock {
            if (_state.value is WhisperModelState.Downloading) return@withLock
            try {
                persistSelectedVariant(variant)
                _selectedVariant.value = variant
                _installedVariants.value = scanInstalledVariants()
                _state.value = resolveDiskState(variant)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _installedVariants.value = runCatching { scanInstalledVariants() }.getOrDefault(_installedVariants.value)
                _state.value = WhisperModelState.Error(
                    failure.message?.takeIf { it.isNotBlank() } ?: "Failed to save Whisper model selection.",
                )
            }
        }
    }


    /** Off-main disk refresh; returns the launched [Job] for deterministic awaiting. */
    fun refreshState(): Job = scope.launch {
        stateMutex.withLock {
            try {
                if (_state.value !is WhisperModelState.Downloading) {
                    _selectedVariant.value = loadSavedVariant()
                }
                _installedVariants.value = scanInstalledVariants()
                if (_state.value !is WhisperModelState.Downloading) {
                    _state.value = resolveDiskState(_selectedVariant.value)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _state.value = WhisperModelState.Error(
                    failure.message?.takeIf { it.isNotBlank() } ?: "Failed to refresh Whisper model state.",
                )
            }
        }
    }


    /**
     * Cancels the active download job BEFORE disconnecting the socket so the blocked
     * read/redirect resolves as a clean cancellation and state restores to disk truth.
     */
    fun cancelActiveDownload() {
        activeDownloadJob?.cancel()
        val conn = activeConnection
        activeConnection = null
        if (conn != null) {
            scope.launch { runCatching { conn.disconnect() } }
        }
    }


    suspend fun downloadModel(
        variant: WhisperModelVariant = _selectedVariant.value,
    ): Boolean = downloadMutex.withLock {
        activeDownloadJob = currentCoroutineContext()[Job]
        try {
            withContext(ioDispatcher) { downloadLocked(variant) }
        } finally {
            activeDownloadJob = null
        }
    }


    private suspend fun downloadLocked(variant: WhisperModelVariant): Boolean {
        val spec = specFor(variant)
        return try {
            stateMutex.withLock {
                AtomicFileStore.ensureDirectory(modelsDirectory, "whisper models")
                persistSelectedVariant(variant)
                _selectedVariant.value = variant
                _state.value = WhisperModelState.Downloading(0)
            }
            downloader.download(spec, modelFile(variant)) { percent ->
                _state.value = WhisperModelState.Downloading(percent)
            }
            stateMutex.withLock {
                _installedVariants.value = scanInstalledVariants()
                _state.value = WhisperModelState.Installed(modelFile(variant).length())
            }
            true
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                stateMutex.withLock {
                    _installedVariants.value = scanInstalledVariants()
                    _state.value = resolveDiskState(variant)
                }
            }
            throw cancelled
        } catch (failure: Exception) {
            if (!currentCoroutineContext().isActive) {
                withContext(NonCancellable) {
                    stateMutex.withLock {
                        _installedVariants.value = scanInstalledVariants()
                        _state.value = resolveDiskState(variant)
                    }
                }
                throw CancellationException("Whisper model download cancelled.").apply {
                    initCause(failure)
                }
            }
            stateMutex.withLock {
                _installedVariants.value = scanInstalledVariants()
                _state.value = WhisperModelState.Error(
                    failure.message?.takeIf { it.isNotBlank() } ?: "The model download failed.",
                )
            }
            false
        }
    }


    /**
     * Thread-safe deletion: cancel + join any active download on this manager, request a
     * lock-free native abort, then unlink target + temp files while holding the EXACT
     * same native lock as transcription. Blocks until native transcription finishes/aborts.
     * Returns true when the variant's files are fully gone.
     */
    suspend fun deleteModelAwait(
        variant: WhisperModelVariant = _selectedVariant.value,
    ): Boolean = withContext(ioDispatcher) {
        val job = activeDownloadJob
        if (job != null) {
            job.cancel()
            val conn = activeConnection
            activeConnection = null
            runCatching { conn?.disconnect() }
            job.join()
            val lateConn = activeConnection
            activeConnection = null
            runCatching { lateConn?.disconnect() }
        } else {
            val conn = activeConnection
            activeConnection = null
            runCatching { conn?.disconnect() }
        }
        downloadMutex.withLock {
            WhisperNativeBridge.requestAbort()
            val removed = WhisperNativeBridge.withNativeLock {
                unlinkModelFilesLocked(variant)
            }
            stateMutex.withLock {
                _installedVariants.value = scanInstalledVariants()
                if (_selectedVariant.value == variant) {
                    _state.value = resolveDiskState(variant)
                }
            }
            removed
        }
    }


    private fun unlinkModelFilesLocked(variant: WhisperModelVariant): Boolean {
        val target = modelFile(variant)
        val targetGone = !target.exists() || target.delete()
        val tempPrefix = "${target.name}."
        val temps = modelsDirectory.listFiles { file ->
            file.isFile && file.name.startsWith(tempPrefix) && file.name.endsWith(".tmp")
        }
        var tempsGone = true
        temps?.forEach { temp ->
            if (!temp.delete()) tempsGone = false
        }
        val legacyTemp = File(modelsDirectory, "${target.name}.tmp")
        if (legacyTemp.exists() && !legacyTemp.delete()) tempsGone = false
        return targetGone && tempsGone
    }


    private fun specFor(variant: WhisperModelVariant): WhisperDownloadSpec =
        customSpec ?: variant.downloadSpec


    private fun scanInstalledVariants(): Set<WhisperModelVariant> =
        WhisperModelVariant.entries.filterTo(LinkedHashSet()) { isInstalled(it) }


    private fun resolveDiskState(variant: WhisperModelVariant): WhisperModelState =
        if (isInstalled(variant)) {
            WhisperModelState.Installed(modelFile(variant).length())
        } else {
            WhisperModelState.NotInstalled
        }


    private fun loadSavedVariant(): WhisperModelVariant {
        val marker = File(modelsDirectory, ACTIVE_MODEL_MARKER)
        val raw = runCatching {
            if (marker.isFile) marker.readText(Charsets.UTF_8).trim() else ""
        }.getOrDefault("")
        return WhisperModelVariant.entries.firstOrNull { it.name == raw } ?: WhisperModelVariant.TINY
    }


    private fun persistSelectedVariant(variant: WhisperModelVariant) {
        AtomicFileStore.ensureDirectory(modelsDirectory, "whisper models")
        AtomicFileStore.writeUtf8Atomically(
            directory = modelsDirectory,
            targetFile = File(modelsDirectory, ACTIVE_MODEL_MARKER),
            tempPrefix = ACTIVE_MODEL_MARKER,
            content = variant.name,
            failureMessage = "Failed to persist the active Whisper model marker atomically.",
        )
    }


    companion object {
        const val ACTIVE_MODEL_MARKER: String = "active_model.txt"
        private val FALLBACK_ORDER = listOf(
            WhisperModelVariant.SMALL,
            WhisperModelVariant.BASE,
            WhisperModelVariant.TINY,
        )
    }
}
