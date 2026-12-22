package com.projectmediapro.app.data.media


import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import com.projectmediapro.app.data.export.requireEnoughSpace
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.log10
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext


/** A finished voiceover take ready to insert at the exact playhead position on its own lane. */
data class RecordedVoiceover(
    val relativePath: String,
    val durationMs: Long,
)


/**
 * Offline AAC voiceover recorder writing directly into [ProjectMediaStorage]
 * (44.1 kHz mono 128 kbps MPEG_4/AAC). Supports pause/resume and a live smoothed dB meter.
 * The amplitude poller is always cancelled AND joined before stop/reset/release so no
 * [MediaRecorder] call can race a concurrent `getMaxAmplitude()` on the poller thread.
 */
class VoiceoverRecorder(
    context: Context,
    private val storage: ProjectMediaStorage,
    private val projectId: String,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
) {
    sealed interface State {
        data object Idle : State
        data class Recording(
            val elapsedMs: Long,
            val amplitudeLevel: Float,
            val dbLevel: Float = MIN_DB,
        ) : State
        data class Error(val message: String) : State
    }


    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val transitionMutex = Mutex()


    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()


    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()


    @Volatile
    private var recorder: MediaRecorder? = null
    private var pollJob: Job? = null
    @Volatile
    private var released = false
    private var outputFile: File? = null
    private var relativePath: String? = null
    @Volatile
    private var startedAtMs: Long = 0L
    @Volatile
    private var pausedAccumulatedMs: Long = 0L
    @Volatile
    private var pausedAtMs: Long = 0L
    private var smoothedLevel: Float = 0f


    val isRecording: Boolean get() = _state.value is State.Recording


    suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        if (released) return@withContext Result.failure(IllegalStateException("VoiceoverRecorder already released"))
        transitionMutex.withLock {
            if (released) return@withLock Result.failure(IllegalStateException("VoiceoverRecorder already released"))
            if (recorder != null || isRecording) return@withLock Result.success(Unit)
            val relative = storage.clipRelativePath(projectId, idProvider(), "m4a")
            val target = storage.resolve(relative)
                ?: return@withLock Result.failure(IllegalStateException("Invalid storage path"))
            target.parentFile?.mkdirs()
            // Record into a .part sibling and atomically rename into the committed clip path on
            // successful stop: a hard kill mid-take can then never leave a moov-less, unplayable
            // .m4a at the real clip path (the .part is swept by OrphanedTempFileCleaner).
            val partFile = File(target.parentFile, target.name + ".part")
            try {
                requireEnoughSpace(
                    directory = target.parentFile ?: storage.rootDirectory(),
                    estimatedWriteBytes = MIN_VOICEOVER_WRITE_BYTES,
                    operationName = "voiceover recording",
                )
            } catch (spaceError: IOException) {
                _state.value = State.Error("Not enough free storage for voiceover recording")
                return@withLock Result.failure(spaceError)
            }
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(appContext)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            try {
                rec.setAudioSource(MediaRecorder.AudioSource.MIC)
                rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                rec.setAudioSamplingRate(SAMPLE_RATE_HZ)
                rec.setAudioChannels(1)
                rec.setAudioEncodingBitRate(BIT_RATE_BPS)
                rec.setOutputFile(partFile.absolutePath)
                rec.prepare()
                rec.start()
                recorder = rec
                outputFile = partFile
                relativePath = relative
                startedAtMs = SystemClock.elapsedRealtime()
                pausedAccumulatedMs = 0L
                pausedAtMs = 0L
                smoothedLevel = 0f
                _isPaused.value = false
                _state.value = State.Recording(0L, 0f, MIN_DB)
                startPolling()
                Result.success(Unit)
            } catch (cancelled: CancellationException) {
                runCatching { rec.release() }
                partFile.delete()
                _state.value = State.Idle
                throw cancelled
            } catch (failure: Exception) {
                runCatching { rec.release() }
                partFile.delete()
                _state.value = State.Error(failure.message ?: "Recorder failed to start")
                Result.failure(failure)
            }
        }
    }


    suspend fun pause(): Boolean = withContext(Dispatchers.IO) {
        transitionMutex.withLock {
            val rec = recorder ?: return@withLock false
            if (_isPaused.value) return@withLock true
            val paused = runCatching { rec.pause() }
            if (paused.isSuccess) {
                pausedAtMs = SystemClock.elapsedRealtime()
                _isPaused.value = true
                true
            } else {
                false
            }
        }
    }


    suspend fun resume(): Boolean = withContext(Dispatchers.IO) {
        transitionMutex.withLock {
            val rec = recorder ?: return@withLock false
            if (!_isPaused.value) return@withLock true
            val resumed = runCatching { rec.resume() }
            if (resumed.isSuccess) {
                pausedAccumulatedMs += (SystemClock.elapsedRealtime() - pausedAtMs).coerceAtLeast(0L)
                pausedAtMs = 0L
                _isPaused.value = false
                true
            } else {
                false
            }
        }
    }


    suspend fun stop(): Result<RecordedVoiceover> = withContext(Dispatchers.IO) {
        transitionMutex.withLock {
            val rec = recorder ?: return@withLock Result.failure(IllegalStateException("Not recording"))
            val relative = relativePath ?: return@withLock Result.failure(IllegalStateException("Missing path"))
            val file = outputFile ?: return@withLock Result.failure(IllegalStateException("Missing file"))
            val stopped = withContext(NonCancellable) {
                pollJob?.cancelAndJoin()
                pollJob = null
                if (_isPaused.value) runCatching { rec.resume() }
                val res = runCatching { rec.stop() }
                runCatching { rec.reset() }
                runCatching { rec.release() }
                recorder = null
                outputFile = null
                relativePath = null
                _isPaused.value = false
                _state.value = State.Idle
                res
            }
            if (stopped.isFailure) {
                file.delete()
                val cause = stopped.exceptionOrNull()
                if (cause is CancellationException) throw cause
                val message = cause?.message ?: "Stop failed"
                _state.value = State.Error(message)
                return@withLock Result.failure(cause ?: IllegalStateException(message))
            }
            val durationMs = MediaProbe.resolveDurationMs(file, audioOnly = true)
            if (durationMs <= 0L) {
                file.delete()
                return@withLock Result.failure(IllegalStateException("Empty recording"))
            }
            // Commit the finished take: atomic rename within the same media directory.
            val committedTarget = storage.resolve(relative)
            if (committedTarget == null) {
                file.delete()
                return@withLock Result.failure(IllegalStateException("Invalid storage path"))
            }
            if (!file.renameTo(committedTarget) &&
                !(file.exists() && committedTarget.isFile && file.length() == committedTarget.length())
            ) {
                file.delete()
                return@withLock Result.failure(IllegalStateException("Failed to commit voiceover recording"))
            }
            Result.success(RecordedVoiceover(relative, durationMs))
        }
    }


    fun cancel() {
        pollJob?.cancel()
        scope.launch(NonCancellable) { teardownActiveRecorderLocked() }
    }


    fun release() {
        released = true
        pollJob?.cancel()
        CoroutineScope(Dispatchers.IO + NonCancellable).launch {
            teardownActiveRecorderLocked()
            scope.cancel()
        }
    }


    private suspend fun teardownActiveRecorderLocked() {
        transitionMutex.withLock {
            pollJob?.cancelAndJoin()
            pollJob = null
            recorder?.let { rec ->
                if (_isPaused.value) runCatching { rec.resume() }
                runCatching { rec.stop() }
                runCatching { rec.reset() }
                runCatching { rec.release() }
            }
            recorder = null
            outputFile?.delete()
            outputFile = null
            relativePath = null
            _isPaused.value = false
            _state.value = State.Idle
        }
    }


    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                delay(POLL_INTERVAL_MS)
                val rec = recorder ?: break
                val now = SystemClock.elapsedRealtime()
                val activePause = if (_isPaused.value && pausedAtMs > 0L) now - pausedAtMs else 0L
                val elapsed = (now - startedAtMs - pausedAccumulatedMs - activePause).coerceAtLeast(0L)
                val raw = if (_isPaused.value) 0 else runCatching { rec.maxAmplitude }.getOrDefault(0)
                val normalized = (raw / 32767f).coerceIn(0f, 1f)
                smoothedLevel = smoothedLevel * 0.6f + normalized * 0.4f
                val db = if (smoothedLevel <= 0.0001f) {
                    MIN_DB
                } else {
                    (20f * log10(smoothedLevel)).coerceIn(MIN_DB, 0f)
                }
                _state.value = State.Recording(elapsed, smoothedLevel, db)
            }
        }
    }


    companion object {
        const val SAMPLE_RATE_HZ = 44_100
        const val BIT_RATE_BPS = 128_000
        // Reserve ~4 MB (~4 minutes of 128 kbps AAC) plus default 64 MB headroom before recording.
        private const val MIN_VOICEOVER_WRITE_BYTES = 4L * 1024L * 1024L
        const val POLL_INTERVAL_MS = 55L
        const val MIN_DB = -60f
    }
}
