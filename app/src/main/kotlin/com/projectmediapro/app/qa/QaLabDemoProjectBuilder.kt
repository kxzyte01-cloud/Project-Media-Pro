package com.projectmediapro.app.qa

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.project.ProjectRepository
import com.projectmediapro.core.model.AudioEnhanceConfig
import com.projectmediapro.core.model.AudioEqPreset
import com.projectmediapro.core.model.BeatEffectKind
import com.projectmediapro.core.model.BeatMarker
import com.projectmediapro.core.model.CanvasAspect
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipTransition
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.ExportBitrate
import com.projectmediapro.core.model.ExportFrameRate
import com.projectmediapro.core.model.ExportQuality
import com.projectmediapro.core.model.KeyframeEasing
import com.projectmediapro.core.model.MuffledSweepConfig
import com.projectmediapro.core.model.MuffledSweepMode
import com.projectmediapro.core.model.NewsOverlayItem
import com.projectmediapro.core.model.NewsTemplateId
import com.projectmediapro.core.model.NewsThemeVariant
import com.projectmediapro.core.model.OverlayKeyframe
import com.projectmediapro.core.model.TextOverlayStyle
import com.projectmediapro.core.model.Track
import com.projectmediapro.core.model.TrackType
import com.projectmediapro.core.model.VideoFilterPreset
import com.projectmediapro.feature.captions.CaptionRepository
import com.projectmediapro.feature.captions.CaptionTemplateId
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pure-JVM offline 120 BPM studio beat WAV generator for the debug-only QA Lab demo project.
 */
object QaLabDemoAudioGenerator {
    const val SAMPLE_RATE_HZ: Int = 44_100
    const val CHANNELS: Int = 1
    const val BITS_PER_SAMPLE: Int = 16

    fun buildDemoBeatWavBytes(durationMs: Long): ByteArray {
        val safeDurationMs = durationMs.coerceIn(1_000L, 60_000L)
        val totalSamples = ((safeDurationMs * SAMPLE_RATE_HZ) / 1_000L).toInt()
        val dataBytes = totalSamples * CHANNELS * (BITS_PER_SAMPLE / 8)
        val out = ByteArrayOutputStream(44 + dataBytes)

        // RIFF/WAVE PCM header (44 bytes)
        writeAscii(out, "RIFF")
        writeIntLE(out, 36 + dataBytes)
        writeAscii(out, "WAVE")
        writeAscii(out, "fmt ")
        writeIntLE(out, 16)
        writeShortLE(out, 1) // PCM
        writeShortLE(out, CHANNELS)
        writeIntLE(out, SAMPLE_RATE_HZ)
        writeIntLE(out, SAMPLE_RATE_HZ * CHANNELS * (BITS_PER_SAMPLE / 8))
        writeShortLE(out, CHANNELS * (BITS_PER_SAMPLE / 8))
        writeShortLE(out, BITS_PER_SAMPLE)
        writeAscii(out, "data")
        writeIntLE(out, dataBytes)

        val chordRootsHz = doubleArrayOf(110.0, 87.31, 130.81, 98.0) // A2, F2, C3, G2
        val samplesPerBeat = SAMPLE_RATE_HZ / 2 // 120 BPM = 0.5s per beat
        var noiseState = 0x12345678

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / SAMPLE_RATE_HZ.toDouble()
            val beatIndex = i / samplesPerBeat
            val beatPos = (i % samplesPerBeat).toDouble() / SAMPLE_RATE_HZ.toDouble()
            val chordHz = chordRootsHz[(beatIndex / 4) % chordRootsHz.size]

            // Punchy 120 BPM kick on every beat
            val kickEnv = exp(-beatPos * 16.0)
            val kickFreq = 52.0 + 115.0 * exp(-beatPos * 32.0)
            val kick = sin(2.0 * PI * kickFreq * beatPos) * kickEnv * 0.42

            // Crisp hi-hat/snare transient on off-beats
            noiseState = noiseState * 1664525 + 1013904223
            val white = ((noiseState ushr 16) and 0x7FFF).toDouble() / 32768.0 - 0.5
            val snareEnv = if (beatIndex % 2 == 1) exp(-beatPos * 26.0) else exp(-beatPos * 60.0) * 0.25
            val perc = white * snareEnv * 0.28

            // Warm saw-like synth triad so muffled low-pass sweep is unmistakably audible
            val root = sin(2.0 * PI * chordHz * t) + 0.35 * sin(4.0 * PI * chordHz * t)
            val fifth = sin(2.0 * PI * (chordHz * 1.5) * t) * 0.45
            val shimmer = sin(2.0 * PI * (chordHz * 4.0) * t) * 0.20 * (0.6 + 0.4 * sin(2.0 * PI * 2.0 * t))
            val synth = (root + fifth + shimmer) * 0.18

            val mixed = (kick + perc + synth).coerceIn(-0.95, 0.95)
            val sample16 = (mixed * 32767.0).toInt().coerceIn(-32768, 32767)
            out.write(sample16 and 0xFF)
            out.write((sample16 ushr 8) and 0xFF)
        }
        return out.toByteArray()
    }

    private fun writeAscii(out: ByteArrayOutputStream, text: String) {
        for (ch in text) out.write(ch.code)
    }

    private fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun writeShortLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }
}

/**
 * Builds a self-contained 16-second debug-only QA Demo Project inside [ProjectMediaStorage]
 * with 4 labeled visual test clips (Color Grade Before/After, Motion/Zoom + Beat Sync,
 * News Studio + Green-Screen PiP), a 120 BPM WAV demo beat with Muffled Sweep, beat markers,
 * static text overlay, and synced lyrics so every feature can be tested in Preview & Export.
 */
object QaLabDemoProjectBuilder {

    private const val CARD_W = 1080
    private const val CARD_H = 1920
    private const val CLIP_DURATION_MS = 4_000L
    private const val TOTAL_DURATION_MS = 16_000L

    suspend fun buildAndSave(
        projectRepository: ProjectRepository,
        captionRepository: CaptionRepository,
        mediaStorage: ProjectMediaStorage,
        templateId: CaptionTemplateId,
        transparentBackground: Boolean,
        fontScale: Float,
    ): String = withContext(Dispatchers.IO) {
        val created = projectRepository.createProject("QA All-Feature Demo")
        val projectId = created.id
        try {
        val clip1Rel = mediaStorage.clipRelativePath(projectId, "qa-clip-1", "png")
        val clip2Rel = mediaStorage.clipRelativePath(projectId, "qa-clip-2", "png")
        val clip3Rel = mediaStorage.clipRelativePath(projectId, "qa-clip-3", "png")
        val clip4Rel = mediaStorage.clipRelativePath(projectId, "qa-clip-4", "png")
        val pipRel = mediaStorage.clipRelativePath(projectId, "qa-pip-chroma", "png")
        val audioRel = mediaStorage.clipRelativePath(projectId, "qa-demo-beat", "wav")

        writeCalibrationCard(
            file = requireNotNull(mediaStorage.resolve(clip1Rel)),
            badge = "CLIP 1 / 4 • 0:00–0:04",
            title = "COLOR GRADE: BEFORE",
            subtitle = "Original neutral calibration card + Lyrics",
            mode = CardMode.COLOR_CALIBRATION,
        )
        writeCalibrationCard(
            file = requireNotNull(mediaStorage.resolve(clip2Rel)),
            badge = "CLIP 2 / 4 • 0:04–0:08",
            title = "COLOR GRADE: AFTER",
            subtitle = "Cinema LUT + Contrast + Warmth + Fade-In",
            mode = CardMode.COLOR_CALIBRATION,
        )
        writeCalibrationCard(
            file = requireNotNull(mediaStorage.resolve(clip3Rel)),
            badge = "CLIP 3 / 4 • 0:08–0:12",
            title = "MOTION + BEAT SYNC",
            subtitle = "Optical Flow + Zoom Keyframe + Muffled Sweep Starts",
            mode = CardMode.MOTION_GRID,
        )
        writeCalibrationCard(
            file = requireNotNull(mediaStorage.resolve(clip4Rel)),
            badge = "CLIP 4 / 4 • 0:12–0:16",
            title = "NEWS + CHROMA PIP",
            subtitle = "Breaking News Lower-Third + Green-Screen PiP Badge",
            mode = CardMode.NEWS_STUDIO,
        )
        writeGreenScreenPipCard(requireNotNull(mediaStorage.resolve(pipRel)))
        writeBytesAtomic(
            requireNotNull(mediaStorage.resolve(audioRel)),
            QaLabDemoAudioGenerator.buildDemoBeatWavBytes(TOTAL_DURATION_MS),
        )

        val videoTrack = Track(
            id = "qa_video_track",
            type = TrackType.VIDEO,
            clips = listOf(
                Clip(
                    id = "qa-clip-1",
                    mediaUri = clip1Rel,
                    startTimeMs = 0L,
                    durationMs = CLIP_DURATION_MS,
                    sourceDurationMs = CLIP_DURATION_MS,
                    isStillImage = true,
                ),
                Clip(
                    id = "qa-clip-2",
                    mediaUri = clip2Rel,
                    startTimeMs = 4_000L,
                    durationMs = CLIP_DURATION_MS,
                    sourceDurationMs = CLIP_DURATION_MS,
                    isStillImage = true,
                    visualEffects = ClipVisualEffects(
                        filter = VideoFilterPreset.CINEMA,
                        contrast = 0.22f,
                        saturation = 0.25f,
                        warmth = 0.20f,
                        transitionIn = ClipTransition.FADE_BLACK,
                        fadeInMs = 500L,
                    ),
                ),
                Clip(
                    id = "qa-clip-3",
                    mediaUri = clip3Rel,
                    startTimeMs = 8_000L,
                    durationMs = CLIP_DURATION_MS,
                    sourceDurationMs = CLIP_DURATION_MS,
                    isStillImage = true,
                    visualEffects = ClipVisualEffects(
                        filter = VideoFilterPreset.CYBER_NEON,
                    ),
                    keyframes = listOf(
                        OverlayKeyframe(timeFraction = 0f, scale = 1.0f, easing = KeyframeEasing.EASE_IN_OUT),
                        OverlayKeyframe(timeFraction = 1f, scale = 1.18f, easing = KeyframeEasing.EASE_IN_OUT),
                    ),
                ),
                Clip(
                    id = "qa-clip-4",
                    mediaUri = clip4Rel,
                    startTimeMs = 12_000L,
                    durationMs = CLIP_DURATION_MS,
                    sourceDurationMs = CLIP_DURATION_MS,
                    isStillImage = true,
                ),
            ),
        )

        val audioTrack = Track(
            id = "qa_audio_track",
            type = TrackType.AUDIO,
            clips = listOf(
                Clip(
                    id = "qa-demo-beat",
                    mediaUri = audioRel,
                    startTimeMs = 0L,
                    durationMs = TOTAL_DURATION_MS,
                    sourceDurationMs = TOTAL_DURATION_MS,
                    volume = 0.9f,
                    audioEnhance = AudioEnhanceConfig(
                        eqPreset = AudioEqPreset.BASS_BOOST,
                        muffledSweep = MuffledSweepConfig(
                            mode = MuffledSweepMode.MIDDLE,
                            startMs = 8_000L,
                            endMs = 13_000L,
                            cutoffHz = 450,
                            transitionMs = 800L,
                        ),
                    ),
                ),
            ),
        )

        val overlayTrack = Track(
            id = "qa_overlay_track",
            type = TrackType.OVERLAY,
            clips = listOf(
                Clip(
                    id = "qa-pip-chroma",
                    mediaUri = pipRel,
                    startTimeMs = 12_000L,
                    durationMs = 3_800L,
                    sourceDurationMs = 3_800L,
                    overlayCenterX = 0.78f,
                    overlayCenterY = 0.22f,
                    overlayWidthFraction = 0.34f,
                ),
            ),
        )

        val textTrack = Track(
            id = "qa_text_track",
            type = TrackType.TEXT,
            clips = listOf(
                Clip(
                    id = "qa-text-header",
                    mediaUri = "",
                    startTimeMs = 0L,
                    durationMs = 3_800L,
                    sourceDurationMs = 3_800L,
                    textContent = "QA EXPORT PARITY",
                    textStyle = TextOverlayStyle(),
                    overlayCenterX = 0.5f,
                    overlayCenterY = 0.14f,
                    overlayWidthFraction = 0.8f,
                ),
            ),
        )

        val beatMarkers = listOf(
            BeatMarker(id = "qa_b1", timeMs = 8_500L, effect = BeatEffectKind.ZOOM_PUNCH),
            BeatMarker(id = "qa_b2", timeMs = 9_500L, effect = BeatEffectKind.FLASH),
            BeatMarker(id = "qa_b3", timeMs = 10_500L, effect = BeatEffectKind.SHAKE),
            BeatMarker(id = "qa_b4", timeMs = 11_500L, effect = BeatEffectKind.ZOOM_PUNCH),
        )

        val newsOverlays = listOf(
            NewsOverlayItem(
                id = "qa_news_1",
                templateId = NewsTemplateId.BREAKING_SHORTS_9_16,
                headline = "QA LAB LIVE TEST — EXPORT PARITY",
                subline = "Color Grade • Motion • Muffled Sweep • Lyrics",
                badgeLabel = "BREAKING",
                tickerText = "LYRICS • COLOR GRADE • MOTION BLUR • MUFFLED SWEEP • NEWS • CHROMA PIP",
                theme = NewsThemeVariant.BROADCAST_RED,
                startTimeMs = 12_000L,
                durationMs = 3_800L,
            ),
        )

        val fullProject = created.copy(
            durationMs = TOTAL_DURATION_MS,
            tracks = listOf(videoTrack, audioTrack, overlayTrack, textTrack),
            canvasAspect = CanvasAspect.RATIO_9_16,
            exportQuality = ExportQuality.FULL_HD_1080P,
            exportFrameRate = ExportFrameRate.FPS_30,
            exportBitrate = ExportBitrate.STANDARD,
            beatMarkers = beatMarkers,
            soundReactiveEnabled = true,
            opticalFlowEnabled = true,
            newsOverlays = newsOverlays,
            updatedAt = System.currentTimeMillis(),
        )
        projectRepository.saveProject(fullProject)

        val demoCaptions = QaLabDefaults.buildDemoCaptionDocument(
            projectId = projectId,
            templateId = templateId,
            transparentBackground = transparentBackground,
            fontScale = fontScale,
        )
        captionRepository.saveCaptions(demoCaptions)
        projectId
        } catch (cancelled: CancellationException) {
            runCatching { projectRepository.deleteProject(projectId) }
            runCatching { mediaStorage.deleteProjectMedia(projectId) }
            throw cancelled
        } catch (err: Throwable) {
            runCatching { projectRepository.deleteProject(projectId) }
            runCatching { mediaStorage.deleteProjectMedia(projectId) }
            throw err
        }
    }

    private enum class CardMode {
        COLOR_CALIBRATION,
        MOTION_GRID,
        NEWS_STUDIO,
    }

    private fun writeCalibrationCard(
        file: File,
        badge: String,
        title: String,
        subtitle: String,
        mode: CardMode,
    ) {
        val bmp = Bitmap.createBitmap(CARD_W, CARD_H, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)

            // Studio gradient background
            paint.shader = LinearGradient(
                0f,
                0f,
                CARD_W.toFloat(),
                CARD_H.toFloat(),
                when (mode) {
                    CardMode.COLOR_CALIBRATION -> intArrayOf(0xFF101828.toInt(), 0xFF1E293B.toInt(), 0xFF0F172A.toInt())
                    CardMode.MOTION_GRID -> intArrayOf(0xFF090D16.toInt(), 0xFF1E1B4B.toInt(), 0xFF0B1120.toInt())
                    CardMode.NEWS_STUDIO -> intArrayOf(0xFF0F172A.toInt(), 0xFF1E293B.toInt(), 0xFF090D16.toInt())
                },
                null,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, CARD_W.toFloat(), CARD_H.toFloat(), paint)
            paint.shader = null

            when (mode) {
                CardMode.COLOR_CALIBRATION -> {
                    // Smooth RGB color gradient bar
                    paint.shader = LinearGradient(
                        80f,
                        0f,
                        CARD_W - 80f,
                        0f,
                        intArrayOf(
                            0xFFFF3B30.toInt(),
                            0xFFFFCC00.toInt(),
                            0xFF34C759.toInt(),
                            0xFF00C7BE.toInt(),
                            0xFF007AFF.toInt(),
                            0xFFAF52DE.toInt(),
                        ),
                        null,
                        Shader.TileMode.CLAMP,
                    )
                    canvas.drawRoundRect(RectF(80f, 440f, CARD_W - 80f, 620f), 24f, 24f, paint)
                    paint.shader = null

                    // 8-step grayscale exposure wedge
                    val stepW = (CARD_W - 160f) / 8f
                    for (i in 0 until 8) {
                        val lum = (i * 255) / 7
                        paint.color = Color.rgb(lum, lum, lum)
                        canvas.drawRect(80f + i * stepW, 660f, 80f + (i + 1) * stepW, 770f, paint)
                    }

                    // Skin-tone & accent swatches
                    val swatches = intArrayOf(
                        0xFFF5CBA7.toInt(),
                        0xFFD4A373.toInt(),
                        0xFF8D5524.toInt(),
                        0xFFE11D48.toInt(),
                        0xFF06B6D4.toInt(),
                        0xFFF59E0B.toInt(),
                    )
                    val swW = (CARD_W - 160f) / swatches.size
                    swatches.forEachIndexed { idx, color ->
                        paint.color = color
                        canvas.drawRoundRect(
                            RectF(86f + idx * swW, 810f, 74f + (idx + 1) * swW, 960f),
                            18f,
                            18f,
                            paint,
                        )
                    }
                }
                CardMode.MOTION_GRID -> {
                    // High-contrast diagonal motion stripes & concentric rings for optical flow / zoom checks
                    paint.color = 0x3338BDF8.toInt()
                    paint.strokeWidth = 6f
                    var x = -CARD_H.toFloat()
                    while (x < CARD_W + CARD_H) {
                        canvas.drawLine(x, 0f, x + CARD_H, CARD_H.toFloat(), paint)
                        x += 120f
                    }
                    paint.style = Paint.Style.STROKE
                    paint.color = 0x99F43F5E.toInt()
                    paint.strokeWidth = 8f
                    for (r in 140..460 step 80) {
                        canvas.drawCircle(CARD_W / 2f, 700f, r.toFloat(), paint)
                    }
                    paint.style = Paint.Style.FILL
                }
                CardMode.NEWS_STUDIO -> {
                    // Subtle broadcast horizon grid
                    paint.color = 0x2294A3B8
                    paint.strokeWidth = 3f
                    for (y in 420..1200 step 90) {
                        canvas.drawLine(60f, y.toFloat(), CARD_W - 60f, y.toFloat(), paint)
                    }
                    for (x in 120..960 step 120) {
                        canvas.drawLine(x.toFloat(), 420f, x.toFloat(), 1200f, paint)
                    }
                }
            }

            // Header badge & labels (placed in upper third so bottom-center lyrics never collide)
            paint.color = 0xFF38BDF8.toInt()
            paint.textSize = 36f
            paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText(badge, CARD_W / 2f, 220f, paint)

            paint.color = Color.WHITE
            paint.textSize = 64f
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            canvas.drawText(title, CARD_W / 2f, 305f, paint)

            paint.color = 0xFFCBD5E1.toInt()
            paint.textSize = 34f
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            canvas.drawText(subtitle, CARD_W / 2f, 365f, paint)

            writeBitmapPngAtomic(file, bmp)
        } finally {
            bmp.recycle()
        }
    }

    private fun writeGreenScreenPipCard(file: File) {
        val bmp = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            // Pure #00FF00 chroma-key green backdrop
            canvas.drawColor(0xFF00FF00.toInt())

            // High-contrast subject emblem in center
            paint.color = 0xFF111827.toInt()
            canvas.drawCircle(240f, 240f, 145f, paint)
            paint.color = 0xFFF43F5E.toInt()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 14f
            canvas.drawCircle(240f, 240f, 145f, paint)

            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            paint.textSize = 48f
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText("CHROMA", 240f, 232f, paint)
            paint.textSize = 34f
            paint.color = 0xFF38BDF8.toInt()
            canvas.drawText("PIP #00FF00", 240f, 282f, paint)

            writeBitmapPngAtomic(file, bmp)
        } finally {
            bmp.recycle()
        }
    }

    private fun writeBitmapPngAtomic(target: File, bitmap: Bitmap) {
        val parent = target.parentFile
        if (parent != null && !parent.isDirectory) parent.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.fd.sync()
            }
            moveAtomically(tmp, target)
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    private fun writeBytesAtomic(target: File, data: ByteArray) {
        val parent = target.parentFile
        if (parent != null && !parent.isDirectory) parent.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(data)
                out.fd.sync()
            }
            moveAtomically(tmp, target)
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    private fun moveAtomically(tempFile: File, targetFile: File) {
        try {
            Files.move(
                tempFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                tempFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }
}
