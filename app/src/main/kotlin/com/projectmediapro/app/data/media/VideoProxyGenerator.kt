package com.projectmediapro.app.data.media

import android.content.Context
import com.projectmediapro.app.data.AtomicFileStore
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.projectmediapro.app.data.export.hasEnoughSpace
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Generates a lightweight 720p H.264 preview proxy ONLY for heavy high-resolution or high-bitrate
 * videos (> 1080p or > 12 Mbps, e.g. 2K/4K phone footage) so editor playback and timeline scrubbing
 * stay smooth at 60 FPS.
 *
 * The original untouched master file remains at [relativePath] and is always used by
 * [com.projectmediapro.app.data.export.Media3VideoExporter] so export quality and speed never suffer.
 */
@androidx.annotation.OptIn(UnstableApi::class)
object VideoProxyGenerator {

    private const val MAX_DIRECT_SHORT_EDGE_PX = 1080
    private const val MAX_DIRECT_LONG_EDGE_PX = 1920
    private const val MAX_DIRECT_BITRATE_BPS = 12_000_000L
    private const val PROXY_LANDSCAPE_HEIGHT_PX = 720
    private const val PROXY_PORTRAIT_HEIGHT_PX = 1280
    private const val PROXY_ESTIMATE_BYTES_PER_MS = 550L
    private const val MAX_PROXY_ESTIMATE_DURATION_MS = 6L * 60L * 60L * 1_000L

    fun shouldGenerateProxy(sourceFile: File, width: Int, height: Int, durationMs: Long): Boolean {
        if (!sourceFile.isFile || durationMs <= 0L) return false
        val shortEdge = minOf(width, height)
        val longEdge = maxOf(width, height)
        if (shortEdge > MAX_DIRECT_SHORT_EDGE_PX || longEdge > MAX_DIRECT_LONG_EDGE_PX) return true
        val avgBitrateBps = (sourceFile.length() * 8_000L) / durationMs.coerceAtLeast(1L)
        return avgBitrateBps > MAX_DIRECT_BITRATE_BPS
    }

    /**
     * Best-effort hardware proxy generation. Returns true if a healthy proxy file is ready,
     * or false if no proxy was needed or hardware transcoding could not complete (caller keeps
     * playing the original file safely).
     */
    suspend fun generateIfNeeded(
        context: Context,
        storage: ProjectMediaStorage,
        relativePath: String,
        width: Int,
        height: Int,
        durationMs: Long,
        rotationDegrees: Int = 0,
        onProgress: (Int) -> Unit = {},
    ): Boolean {
        val sourceFile = storage.resolve(relativePath) ?: return false
        if (!shouldGenerateProxy(sourceFile, width, height, durationMs)) return false
        val proxyFile = storage.proxyFileFor(relativePath) ?: return false
        if (ProjectMediaHealthChecker.isHealthyMediaFile(proxyFile)) return true

        val proxyDir = proxyFile.parentFile ?: return false
        if (!proxyDir.exists() && !proxyDir.mkdirs() && !proxyDir.isDirectory) return false
        // 720p H.264 + AAC proxy averages ~4.4 Mbps (~550 bytes/ms). Skip cleanly if disk is tight.
        val estimatedProxyBytes = (durationMs.coerceAtLeast(0L).coerceAtMost(MAX_PROXY_ESTIMATE_DURATION_MS)) * PROXY_ESTIMATE_BYTES_PER_MS
        if (!hasEnoughSpace(proxyDir, estimatedProxyBytes)) return false
        val tempFile = File(proxyDir, "${proxyFile.name}.tmp")
        if (tempFile.exists()) tempFile.delete()

        val appContext = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        return try {
            val ok = suspendCancellableCoroutine<Boolean> { cont ->
                val finished = AtomicBoolean(false)
                var activeTransformer: Transformer? = null
                val progressHolder = ProgressHolder()
                var lastReportedPct = -1
                val progressPoller = object : Runnable {
                    override fun run() {
                        if (finished.get() || !cont.isActive) return
                        val state = runCatching { activeTransformer?.getProgress(progressHolder) }.getOrNull()
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                            val pct = progressHolder.progress.coerceIn(0, 100)
                            if (pct > lastReportedPct) {
                                lastReportedPct = pct
                                onProgress(pct)
                            }
                        }
                        if (!finished.get() && cont.isActive) {
                            mainHandler.postDelayed(this, 250L)
                        }
                    }
                }

                mainHandler.post {
                    if (!cont.isActive) return@post
                    try {
                        val transformer = Transformer.Builder(appContext)
                            .setVideoMimeType(MimeTypes.VIDEO_H264)
                            .setAudioMimeType(MimeTypes.AUDIO_AAC)
                            .addListener(object : Transformer.Listener {
                                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                    mainHandler.removeCallbacks(progressPoller)
                                    if (finished.compareAndSet(false, true) && cont.isActive) {
                                        onProgress(100)
                                        cont.resume(true)
                                    }
                                }

                                override fun onError(
                                    composition: Composition,
                                    exportResult: ExportResult,
                                    exportException: ExportException,
                                ) {
                                    mainHandler.removeCallbacks(progressPoller)
                                    if (finished.compareAndSet(false, true) && cont.isActive) {
                                        cont.resume(false)
                                    }
                                }
                            })
                            .build()
                        activeTransformer = transformer

                        val normalizedRot = ((rotationDegrees % 360) + 360) % 360
                        val displayW = if (normalizedRot == 90 || normalizedRot == 270) height else width
                        val displayH = if (normalizedRot == 90 || normalizedRot == 270) width else height
                        val targetHeight = if (displayH > displayW) PROXY_PORTRAIT_HEIGHT_PX else PROXY_LANDSCAPE_HEIGHT_PX
                        val editedItem = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(sourceFile)))
                            .setEffects(
                                Effects(
                                    emptyList(),
                                    listOf(Presentation.createForHeight(targetHeight)),
                                ),
                            )
                            .build()
                        transformer.start(editedItem, tempFile.absolutePath)
                        onProgress(0)
                        mainHandler.postDelayed(progressPoller, 250L)
                    } catch (ignored: Exception) {
                        mainHandler.removeCallbacks(progressPoller)
                        if (finished.compareAndSet(false, true) && cont.isActive) {
                            cont.resume(false)
                        }
                    }
                }

                cont.invokeOnCancellation {
                    finished.set(true)
                    mainHandler.post {
                        mainHandler.removeCallbacks(progressPoller)
                        runCatching { activeTransformer?.cancel() }
                        runCatching { if (tempFile.exists()) tempFile.delete() }
                    }
                }
            }

            if (ok && ProjectMediaHealthChecker.isHealthyMediaFile(tempFile)) {
                runCatching {
                    AtomicFileStore.atomicMove(tempFile, proxyFile)
                    true
                }.getOrElse {
                    runCatching { if (tempFile.exists()) tempFile.delete() }
                    false
                }
            } else {
                if (tempFile.exists()) tempFile.delete()
                false
            }
        } catch (cancelled: CancellationException) {
            if (tempFile.exists()) tempFile.delete()
            throw cancelled
        } catch (ignored: Exception) {
            if (tempFile.exists()) tempFile.delete()
            false
        }
    }
}
