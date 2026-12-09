package com.projectmediapro.app.qa

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import com.projectmediapro.app.data.export.ExportResolutionPlanner
import com.projectmediapro.app.data.template.TemplatePackCodec
import com.projectmediapro.app.di.AppContainer
import com.projectmediapro.app.playback.AudioLaneKind
import com.projectmediapro.app.playback.AudioLaneScheduler
import com.projectmediapro.app.playback.PlaybackAudioClip
import com.projectmediapro.app.playback.PlaybackClock
import com.projectmediapro.app.playback.PlaybackLane
import com.projectmediapro.app.playback.PlaybackTimeline
import com.projectmediapro.app.playback.PlaybackVideoSegment
import com.projectmediapro.app.playback.StudioPlaybackEngine
import com.projectmediapro.app.playback.dsp.AudioDspConfig
import com.projectmediapro.app.playback.effects.ColorGradeParams
import com.projectmediapro.app.playback.effects.RainGlassParams
import com.projectmediapro.core.model.AudioLane
import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ExportQuality
import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.SpeedRampPreset
import com.projectmediapro.core.model.Template
import com.projectmediapro.core.model.TimelineSanitizer
import com.projectmediapro.core.model.Track
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.feature.captions.CaptionCanvasRenderer
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionStyle
import com.projectmediapro.feature.captions.CaptionTemplateId
import com.projectmediapro.feature.captions.CaptionWord
import com.projectmediapro.feature.captions.LrcCaptionCodec
import com.projectmediapro.feature.captions.LyricsPacingEngine
import com.projectmediapro.feature.captions.OnnxModelVariant
import com.projectmediapro.feature.captions.ReflectiveSherpaBackend
import com.projectmediapro.feature.captions.SoloMaskingAndAlignmentMath
import com.projectmediapro.feature.captions.SrtCaptionCodec
import com.projectmediapro.feature.captions.TimedAcousticToken
import com.projectmediapro.feature.captions.WhisperModelVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Executes 9 isolated, real-engine on-device QA probes sequentially so a single failure
 * never aborts the remaining checks, plus an optional 1-second real Media3 export smoke test.
 * Cleans up all temporary files and projects in `NonCancellable` `finally` blocks.
 */
@androidx.annotation.OptIn(UnstableApi::class)
object QaLabSuiteRunner {

    const val CORE_PROBE_COUNT: Int = 9
    const val EXPORT_SMOKE_PROBE_ID: String = "export_smoke_1s"

    suspend fun runAllProbes(
        context: Context,
        container: AppContainer,
        onProbeProgress: (completedIndex: Int, total: Int, latest: QaProbeResult) -> Unit,
    ): List<QaProbeResult> {
        val appContext = context.applicationContext
        val probeDefs: List<Pair<String, suspend () -> Pair<QaProbeStatus, String>>> = listOf(
            "storage_vault" to { probeStorageVault(container) },
            "project_persistence" to { probeProjectPersistence(container) },
            "templates_pack_codec" to { probeTemplatesPackCodec(container) },
            "timeline_10m_clock" to { probeTenMinuteTimelineAndClock() },
            "audio_lane_playback" to { probeAudioLaneAndPlaybackEngine(appContext) },
            "pcm_and_vocal_dsp" to { probePcmAndVocalDsp(appContext, container) },
            "captions_codecs_render" to { probeCaptionsCodecsAndCanvasRender() },
            "ai_models_runtime" to { probeOfflineAiModelsAndCapSanity(container) },
            "export_planner" to { probeExportResolutionPlanner() },
        )

        val titles = mapOf(
            "storage_vault" to "1. Storage & Media Vault",
            "project_persistence" to "2. Project Save / Reload",
            "templates_pack_codec" to "3. Templates Pack Codec",
            "timeline_10m_clock" to "4. 10-Min Timeline & Clock Math",
            "audio_lane_playback" to "5. Audio Lane & Playback Engine",
            "pcm_and_vocal_dsp" to "6. PCM Decode & English Vocal DSP",
            "captions_codecs_render" to "7. Captions Codecs & Canvas Render",
            "ai_models_runtime" to "8. Offline AI Models & Cap Sanity",
            "export_planner" to "9. Export Resolution Planner",
        )

        val results = ArrayList<QaProbeResult>(probeDefs.size)
        for ((index, entry) in probeDefs.withIndex()) {
            val (id, block) = entry
            val title = titles[id] ?: id
            QaCrashBlackBox.recordBreadcrumb("qa_probe:$id")
            val started = SystemClock.elapsedRealtime()
            val result = try {
                val (status, detail) = block()
                QaProbeResult(
                    id = id,
                    title = title,
                    status = status,
                    durationMs = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L),
                    detail = detail,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                QaProbeResult(
                    id = id,
                    title = title,
                    status = QaProbeStatus.FAIL,
                    durationMs = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L),
                    detail = "${t.javaClass.simpleName}: ${t.message ?: "unexpected error"}",
                )
            }
            results.add(result)
            onProbeProgress(index + 1, probeDefs.size, result)
        }
        QaCrashBlackBox.recordBreadcrumb("qa_suite_done")
        return results
    }

    /**
     * Optional real 1-second Media3 Transformer export smoke test.
     * Synthesizes a 360x640 PNG + 1-second 16 kHz WAV, exports to cache, verifies
     * non-empty MP4 output via MediaMetadataRetriever, and deletes all temporary files.
     */
    suspend fun runExportSmokeTest(
        context: Context,
        container: AppContainer,
    ): QaProbeResult {
        val appContext = context.applicationContext
        QaCrashBlackBox.recordBreadcrumb("qa_probe:$EXPORT_SMOKE_PROBE_ID")
        val started = SystemClock.elapsedRealtime()
        val projectId = "qa_exp_smoke_${UUID.randomUUID().toString().take(6)}"
        val outMp4 = File(appContext.cacheDir, "${projectId}.mp4")
        return try {
            val (status, detail) = withContext(Dispatchers.IO) {
                val imgRel = container.mediaStorage.clipRelativePath(projectId, "still_frame", "png")
                val imgFile = container.mediaStorage.resolve(imgRel)
                    ?: return@withContext QaProbeStatus.FAIL to "Could not resolve synthetic PNG path"
                writeSyntheticTestPng(imgFile, width = 360, height = 640)

                val wavRel = container.mediaStorage.clipRelativePath(projectId, "tone_1s", "wav")
                val wavFile = container.mediaStorage.resolve(wavRel)
                    ?: return@withContext QaProbeStatus.FAIL to "Could not resolve synthetic WAV path"
                QaSyntheticMediaGenerator.writeToneWav(wavFile, durationMs = 1_000L, sampleRateHz = 16_000)

                val now = System.currentTimeMillis()
                val project = Project(
                    id = projectId,
                    title = "QA 1s Export Smoke",
                    durationMs = 1_000L,
                    tracks = listOf(
                        Track(
                            id = "v-smoke",
                            type = TrackType.VIDEO,
                            clips = listOf(
                                Clip(
                                    id = "c-still",
                                    mediaUri = imgRel,
                                    startTimeMs = 0L,
                                    durationMs = 1_000L,
                                    trimStartMs = 0L,
                                    trimEndMs = 1_000L,
                                    sourceDurationMs = 1_000L,
                                    isStillImage = true,
                                ),
                            ),
                        ),
                        Track(
                            id = "a-smoke",
                            type = TrackType.AUDIO,
                            audioLane = AudioLane.MUSIC,
                            clips = listOf(
                                Clip(
                                    id = "c-wav",
                                    mediaUri = wavRel,
                                    startTimeMs = 0L,
                                    durationMs = 1_000L,
                                    trimStartMs = 0L,
                                    trimEndMs = 1_000L,
                                    sourceDurationMs = 1_000L,
                                ),
                            ),
                        ),
                    ),
                    canvasAspect = CanvasAspect.RATIO_9_16,
                    exportQuality = ExportQuality.HD_720P,
                    createdAt = now,
                    updatedAt = now,
                )

                container.videoExporter.export(
                    project = project,
                    mediaStorage = container.mediaStorage,
                    outputFile = outMp4,
                    captionDocument = null,
                )

                if (!outMp4.isFile || outMp4.length() < 1024L) {
                    return@withContext QaProbeStatus.FAIL to "Exported MP4 missing or too small (${outMp4.length()} B)"
                }

                val durationMs = probeMp4DurationMs(outMp4)
                val sizeKb = outMp4.length() / 1024L
                if (durationMs <= 0L) {
                    QaProbeStatus.WARN to "MP4 written (${sizeKb} KB), metadata duration unavailable"
                } else {
                    QaProbeStatus.PASS to "Real Media3 MP4 export OK (${sizeKb} KB, ${durationMs} ms)"
                }
            }
            QaProbeResult(
                id = EXPORT_SMOKE_PROBE_ID,
                title = "10. Real 1s Media3 Export Smoke",
                status = status,
                durationMs = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L),
                detail = detail,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            QaProbeResult(
                id = EXPORT_SMOKE_PROBE_ID,
                title = "10. Real 1s Media3 Export Smoke",
                status = QaProbeStatus.FAIL,
                durationMs = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L),
                detail = "${t.javaClass.simpleName}: ${t.message ?: "export failed"}",
            )
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { container.mediaStorage.deleteProjectMedia(projectId) }
                runCatching { if (outMp4.exists()) outMp4.delete() }
            }
        }
    }

    internal fun writeSyntheticTestPng(outFile: File, width: Int, height: Int) {
        outFile.parentFile?.mkdirs()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(11, 15, 23))
            val paint = Paint().apply { color = Color.rgb(56, 189, 248) }
            canvas.drawRect(24f, height * 0.4f, width - 24f, height * 0.6f, paint)
            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 90, fos)
                fos.flush()
            }
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun probeMp4DurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private suspend fun probeStorageVault(container: AppContainer): Pair<QaProbeStatus, String> =
        withContext(Dispatchers.IO) {
            val storage = container.mediaStorage
            val freeMb = storage.availableBytes() / (1024L * 1024L)
            val blocked = storage.resolve("../escape.mp4")
            if (blocked != null) {
                return@withContext QaProbeStatus.FAIL to "Path traversal guard failed"
            }
            val rel = storage.clipRelativePath("qa_probe_tmp", "probe_${UUID.randomUUID().toString().take(6)}", "wav")
            val target = storage.resolve(rel)
                ?: return@withContext QaProbeStatus.FAIL to "Could not resolve vault path"
            try {
                QaSyntheticMediaGenerator.writeToneWav(target, durationMs = 250L)
                if (!target.isFile || target.length() < 44L) {
                    return@withContext QaProbeStatus.FAIL to "Vault write verification failed"
                }
            } finally {
                storage.deleteProjectMedia("qa_probe_tmp")
            }
            val status = if (freeMb < 200L) QaProbeStatus.WARN else QaProbeStatus.PASS
            status to "Vault R/W + traversal guard OK · ${freeMb} MB free"
        }

    private suspend fun probeProjectPersistence(container: AppContainer): Pair<QaProbeStatus, String> =
        withContext(Dispatchers.IO) {
            val id = "qa_persist_${UUID.randomUUID().toString().take(8)}"
            val now = System.currentTimeMillis()
            val sample = Project(
                id = id,
                title = "QA Persistence Probe",
                durationMs = 12_000L,
                tracks = listOf(
                    Track(
                        id = "t-text",
                        type = TrackType.TEXT,
                        clips = listOf(
                            Clip(id = "c1", mediaUri = "", startTimeMs = 0L, durationMs = 12_000L, textContent = "Probe"),
                        ),
                    ),
                ),
                createdAt = now,
                updatedAt = now,
            )
            try {
                container.projectRepository.saveProject(sample)
                val loaded = container.projectRepository.getProject(id)
                    ?: return@withContext QaProbeStatus.FAIL to "Reloaded project was null"
                if (loaded.title != sample.title || loaded.tracks.size != 1) {
                    return@withContext QaProbeStatus.FAIL to "Reloaded project fields mismatched"
                }
                QaProbeStatus.PASS to "Saved and reloaded project cleanly"
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { container.projectRepository.deleteProject(id) }
                }
            }
        }

    private suspend fun probeTemplatesPackCodec(container: AppContainer): Pair<QaProbeStatus, String> =
        withContext(Dispatchers.IO) {
            val probeId = "qa_tpl_${UUID.randomUUID().toString().take(6)}"
            val sampleTemplate = Template(
                id = probeId,
                name = "QA Template Probe",
                description = "Synthetic template pack round-trip",
                canvasAspect = CanvasAspect.RATIO_9_16,
            )
            val baos = ByteArrayOutputStream()
            TemplatePackCodec.exportTemplatePack(
                template = sampleTemplate,
                mediaStorage = container.templateMediaStorage,
                outputStream = baos,
            )
            val zipBytes = baos.toByteArray()
            if (zipBytes.isEmpty()) {
                return@withContext QaProbeStatus.FAIL to "Exported template pack was empty"
            }
            val importedId = "qa_tpl_imp_${UUID.randomUUID().toString().take(6)}"
            try {
                val imported = TemplatePackCodec.importTemplatePack(
                    inputStream = ByteArrayInputStream(zipBytes),
                    mediaStorage = container.templateMediaStorage,
                    idProvider = { importedId },
                )
                if (imported.name != sampleTemplate.name || imported.canvasAspect != CanvasAspect.RATIO_9_16) {
                    return@withContext QaProbeStatus.FAIL to "Template pack round-trip field mismatch"
                }
                QaProbeStatus.PASS to "TemplatePackCodec zip export/import OK (${zipBytes.size} B)"
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { container.templateMediaStorage.deleteProjectMedia(importedId) }
                }
            }
        }

    private suspend fun probeTenMinuteTimelineAndClock(): Pair<QaProbeStatus, String> =
        withContext(Dispatchers.Default) {
            val tenMinMs = 600_000L
            val videoSeg = PlaybackVideoSegment(
                clipId = "v10m",
                path = "/tmp/virtual_10m.mp4",
                trimStartMs = 0L,
                trimEndMs = tenMinMs,
                sourceDurationMs = tenMinMs,
                isStillImage = false,
                stillDurationMs = 0L,
                playbackSpeed = 1f,
                speedRamp = SpeedRampPreset.NONE,
                audio = AudioDspConfig(),
                grade = ColorGradeParams(),
                rain = RainGlassParams(),
            )
            val clock = PlaybackClock(listOf(videoSeg))
            val target = clock.timelineToSource(300_000L)
                ?: return@withContext QaProbeStatus.FAIL to "10-min midpoint seek returned null"
            val roundTrip = clock.playerToTimeline(target.playerIndex, target.sourcePositionMs)
            if (roundTrip != 300_000L) {
                return@withContext QaProbeStatus.FAIL to "Clock round-trip drifted: $roundTrip vs 300000"
            }
            val audioClip = PlaybackAudioClip(
                clipId = "a1",
                path = "/tmp/virtual_song.wav",
                startTimeMs = 5_000L,
                trimStartMs = 0L,
                trimEndMs = 180_000L,
                playbackSpeed = 1f,
                speedRamp = SpeedRampPreset.NONE,
                audio = AudioDspConfig(),
                sourceDurationMs = 180_000L,
            )
            val slots = AudioLaneScheduler.build(listOf(audioClip), tenMinMs)
            if (slots.size != 3) {
                return@withContext QaProbeStatus.FAIL to "Expected 3 lane slots (gap/clip/tail), got ${slots.size}"
            }
            val safeAdd = TimelineSanitizer.saturatingAdd(Long.MAX_VALUE - 5L, 50L)
            if (safeAdd != Long.MAX_VALUE) {
                return@withContext QaProbeStatus.FAIL to "saturatingAdd overflowed"
            }
            QaProbeStatus.PASS to "10-min clock round-trip & 3-slot audio scheduler OK"
        }

    private suspend fun probeAudioLaneAndPlaybackEngine(appContext: Context): Pair<QaProbeStatus, String> {
        val tempWav = withContext(Dispatchers.IO) {
            val file = File(appContext.cacheDir, "qa_probe_audio_${UUID.randomUUID().toString().take(6)}.wav")
            QaSyntheticMediaGenerator.writeToneWav(file, durationMs = 2_000L, sampleRateHz = 16_000)
        }
        return try {
            withContext(Dispatchers.Main) {
                val engine = StudioPlaybackEngine(appContext)
                try {
                    val audioClip = PlaybackAudioClip(
                        clipId = "qa-a1",
                        path = tempWav.absolutePath,
                        startTimeMs = 200L,
                        trimStartMs = 0L,
                        trimEndMs = 2_000L,
                        playbackSpeed = 1f,
                        speedRamp = SpeedRampPreset.NONE,
                        audio = AudioDspConfig(muted = true),
                        sourceDurationMs = 2_000L,
                    )
                    val timeline = PlaybackTimeline(
                        videoSegments = emptyList(),
                        audioLanes = listOf(PlaybackLane(AudioLaneKind.MUSIC, listOf(audioClip))),
                        totalDurationMs = 2_200L,
                    )
                    engine.setMasterMuted(true)
                    engine.submitTimeline(timeline)
                    engine.seekTo(0L, isScrubbing = false)
                    engine.play()
                    delay(120L)
                    val posAfterPlay = engine.currentPositionMs()
                    engine.pause()
                    val diag = engine.diagnostic.value
                    if (diag != null && diag.fatal) {
                        QaProbeStatus.FAIL to "Playback diagnostic: ${diag.message}"
                    } else if (posAfterPlay >= 2_150L) {
                        QaProbeStatus.FAIL to "Playhead jumped to end ($posAfterPlay ms / 2200 ms)"
                    } else {
                        QaProbeStatus.PASS to "AudioLane ConcatenatingMediaSource2 + Play OK (at ${posAfterPlay} ms)"
                    }
                } finally {
                    engine.release()
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { runCatching { tempWav.delete() } }
        }
    }

    private suspend fun probePcmAndVocalDsp(
        appContext: Context,
        container: AppContainer,
    ): Pair<QaProbeStatus, String> = withContext(Dispatchers.IO) {
        val tempWav = File(appContext.cacheDir, "qa_probe_pcm_${UUID.randomUUID().toString().take(6)}.wav")
        try {
            QaSyntheticMediaGenerator.writeToneWav(tempWav, durationMs = 1_500L, sampleRateHz = 16_000)
            val pcm = container.pcmAudioExtractor.extractMono16k(tempWav, 0L, 1_500L)
            if (pcm.size < 8_000) {
                return@withContext QaProbeStatus.FAIL to "PCM extractor returned too few samples (${pcm.size})"
            }
            val floats = FloatArray(pcm.size) { i -> (pcm[i] / 32768f).coerceIn(-1f, 1f) }
            SoloMaskingAndAlignmentMath.preprocessVocalsForAsrInPlace(floats, 16_000)
            val filtered = SoloMaskingAndAlignmentMath.filterEnglishHallucinations(
                listOf(
                    TimedAcousticToken("中文", 0.1, 0.3),
                    TimedAcousticToken("don't", 0.4, 0.8),
                    TimedAcousticToken("2025年", 0.9, 1.1),
                ),
            )
            if (filtered.map { it.text } != listOf("don't")) {
                return@withContext QaProbeStatus.FAIL to "English hallucination filter mismatch: ${filtered.map { it.text }}"
            }
            QaProbeStatus.PASS to "Decoded ${pcm.size} PCM samples + vocal DSP & CJK filter OK"
        } finally {
            runCatching { tempWav.delete() }
        }
    }

    private suspend fun probeCaptionsCodecsAndCanvasRender(): Pair<QaProbeStatus, String> =
        withContext(Dispatchers.Default) {
            val words = listOf(
                CaptionWord(id = "w1", text = "Midnight", startUs = 200_000L, endUs = 900_000L),
                CaptionWord(id = "w2", text = "highway", startUs = 950_000L, endUs = 1_700_000L),
            )
            val lines = LyricsPacingEngine.buildLines(words = words, style = CaptionStyle())
            val doc = CaptionDocument(
                projectId = "qa-cap",
                rawWords = words,
                lines = lines,
                style = CaptionStyle(templateId = CaptionTemplateId.entries.first()),
            )
            val srt = SrtCaptionCodec.encode(doc)
            val decodedSrt = SrtCaptionCodec.decode("qa-cap", srt)
            if (decodedSrt.lines.isEmpty()) {
                return@withContext QaProbeStatus.FAIL to "SRT round-trip returned 0 lines"
            }
            val decodedLrc = LrcCaptionCodec.decode("qa-cap", "[00:00.20]Midnight highway\n[00:02.00]Neon lights")
            if (decodedLrc.lines.size < 2) {
                return@withContext QaProbeStatus.FAIL to "LRC decode returned ${decodedLrc.lines.size} lines"
            }
            val renderer = CaptionCanvasRenderer()
            val bitmap = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
            try {
                renderer.updateDocument(doc)
                val drawn = renderer.drawFrame(Canvas(bitmap), 360, 640, 500L)
                if (!drawn) {
                    return@withContext QaProbeStatus.WARN to "Codecs OK, Canvas renderer returned no active frame"
                }
            } finally {
                renderer.release()
                if (!bitmap.isRecycled) bitmap.recycle()
            }
            QaProbeStatus.PASS to "SRT/LRC codecs + 360x640 CaptionCanvasRenderer draw OK"
        }

    private suspend fun probeOfflineAiModelsAndCapSanity(container: AppContainer): Pair<QaProbeStatus, String> =
        withContext(Dispatchers.IO) {
            for (variant in OnnxModelVariant.entries) {
                if (variant.maxAllowedBytes <= variant.expectedArchiveBytes) {
                    return@withContext QaProbeStatus.FAIL to
                        "${variant.name} cap (${variant.maxAllowedBytes}) <= expected (${variant.expectedArchiveBytes})"
                }
                if (!variant.downloadUrl.startsWith("https://") || variant.requiredMarkerFile.isBlank()) {
                    return@withContext QaProbeStatus.FAIL to "${variant.name} has invalid URL or marker config"
                }
            }
            container.onnxModelManager.refreshState()
            val sherpaLoaded = ReflectiveSherpaBackend().isNativeRuntimeAvailable()
            val onnxInstalled = OnnxModelVariant.entries.filter { container.onnxModelManager.isInstalled(it) }
            val whisperInstalled = WhisperModelVariant.entries.filter { container.whisperModelManager.isInstalled(it) }
            val onnxSummary = if (onnxInstalled.isEmpty()) "none" else onnxInstalled.joinToString { it.name }
            val whisperSummary = if (whisperInstalled.isEmpty()) "none" else whisperInstalled.joinToString { it.name }
            val detail = "caps=OK | sherpa-jni=${if (sherpaLoaded) "OK" else "MISSING"} | ONNX=[$onnxSummary] | Whisper=[$whisperSummary]"
            when {
                !sherpaLoaded -> QaProbeStatus.FAIL to detail
                onnxInstalled.isEmpty() && whisperInstalled.isEmpty() -> QaProbeStatus.WARN to "$detail (download Zipformer EN in Settings)"
                else -> QaProbeStatus.PASS to detail
            }
        }

    private suspend fun probeExportResolutionPlanner(): Pair<QaProbeStatus, String> =
        withContext(Dispatchers.Default) {
            val aspects = listOf(CanvasAspect.RATIO_9_16, CanvasAspect.RATIO_16_9, CanvasAspect.RATIO_1_1)
            val qualities = listOf(ExportQuality.HD_720P, ExportQuality.FULL_HD_1080P)
            var checked = 0
            for (aspect in aspects) {
                for (quality in qualities) {
                    val spec = ExportResolutionPlanner.plan(
                        project = Project(
                            id = "qa-exp",
                            title = "QA",
                            canvasAspect = aspect,
                            exportQuality = quality,
                        ),
                        sourceWidth = 1080,
                        sourceHeight = 1920,
                    )
                    if (spec.width <= 0 || spec.height <= 0 || spec.width % 2 != 0 || spec.height % 2 != 0) {
                        return@withContext QaProbeStatus.FAIL to "Invalid odd/zero export size ${spec.width}x${spec.height}"
                    }
                    checked++
                }
            }
            QaProbeStatus.PASS to "Validated $checked aspect/quality export specs (all even dimensions)"
        }
}
