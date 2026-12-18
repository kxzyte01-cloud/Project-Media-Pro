package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Renders continuous, palette-matched ambient instrumental animations for custom cinematic
 * lyric templates during inter-line pauses, intros, and outros so the stage never cuts
 * abruptly to a black screen between lyrics.
 *
 * Zero per-frame allocations; 100% deterministic from media time [positionMs].
 */
internal class AmbientInterludeStageRenderer {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.14f
    }
    private val rect = RectF()

    fun draw(
        templateId: CaptionTemplateId,
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        positionMs: Long,
        beatGlow: Float,
        playbackSpeed: Float,
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0) return false
        val vw = widthPx.toFloat()
        val vh = heightPx.toFloat()
        val u = min(vw, vh) / 360f
        val sp = SyncMath.speed(playbackSpeed)
        val es = SyncMath.effSec(positionMs, sp)
        val beat = SyncMath.clamp01(beatGlow)
        val cx = vw * 0.5f
        val cy = vh * 0.5f

        val palette = paletteFor(templateId)
        val primaryArgb = palette.primaryArgb
        val secondaryArgb = palette.secondaryArgb
        val isLightPaper = palette.isLightPaper

        // Only full-canvas opaque templates paint a solid stage; overlay templates keep the user's video visible
        if (palette.opaqueBackdrop) {
            bgPaint.color = palette.bgArgb
            canvas.drawRect(0f, 0f, vw, vh, bgPaint)
        } else {
            bgPaint.color = withAlpha(palette.bgArgb, 0.22f)
            canvas.drawRect(0f, 0f, vw, vh, bgPaint)
        }

        when (templateId) {
            CaptionTemplateId.RISOGRAPH_OVERPRINT -> drawRisographIdle(canvas, vw, vh, cx, cy, u, es, beat, primaryArgb, secondaryArgb)
            CaptionTemplateId.RGB_MONITOR -> drawRgbMonitorIdle(canvas, vw, vh, cx, cy, u, es, beat, primaryArgb, secondaryArgb)
            CaptionTemplateId.DRAFTING_BLUEPRINT -> drawBlueprintIdle(canvas, vw, vh, cx, cy, u, es, beat, primaryArgb, secondaryArgb)
            CaptionTemplateId.CRIMSON_DOME_RAIN -> drawCrimsonRainIdle(canvas, vw, vh, cx, cy, u, es, beat, primaryArgb, secondaryArgb)
            else -> drawGenericAmbientStage(canvas, vw, vh, cx, cy, u, es, beat, primaryArgb, secondaryArgb, isLightPaper)
        }
        return true
    }

    private fun drawRisographIdle(
        canvas: Canvas,
        vw: Float,
        vh: Float,
        cx: Float,
        cy: Float,
        u: Float,
        es: Float,
        beat: Float,
        cyan: Int,
        magenta: Int,
    ) {
        val r = min(vw, vh) * (0.14f + 0.015f * sin(es * 1.1f) + beat * 0.02f)
        val driftX = sin(es * 0.7f) * 8f * u
        val driftY = cos(es * 0.55f) * 6f * u

        // Misregistered dual-ink riso rings
        linePaint.strokeWidth = 2.4f * u
        linePaint.color = withAlpha(cyan, 0.55f)
        canvas.drawCircle(cx - driftX, cy - driftY, r, linePaint)
        linePaint.color = withAlpha(magenta, 0.55f)
        canvas.drawCircle(cx + driftX, cy + driftY, r * 1.02f, linePaint)

        // Registration crop marks in corners
        val pad = 22f * u
        val arm = 12f * u
        linePaint.strokeWidth = 1.2f * u
        linePaint.color = withAlpha(0xFF1F2937.toInt(), 0.35f)
        canvas.drawLine(pad, pad, pad + arm, pad, linePaint)
        canvas.drawLine(pad, pad, pad, pad + arm, linePaint)
        canvas.drawLine(vw - pad, pad, vw - pad - arm, pad, linePaint)
        canvas.drawLine(vw - pad, pad, vw - pad, pad + arm, linePaint)
        canvas.drawLine(pad, vh - pad, pad + arm, vh - pad, linePaint)
        canvas.drawLine(pad, vh - pad, pad, vh - pad - arm, linePaint)
        canvas.drawLine(vw - pad, vh - pad, vw - pad - arm, vh - pad, linePaint)
        canvas.drawLine(vw - pad, vh - pad, vw - pad, vh - pad - arm, linePaint)

        drawPulseBars(canvas, cx, cy, u, es, beat, cyan, magenta)
    }

    private fun drawRgbMonitorIdle(
        canvas: Canvas,
        vw: Float,
        vh: Float,
        cx: Float,
        cy: Float,
        u: Float,
        es: Float,
        beat: Float,
        phosphor: Int,
        accent: Int,
    ) {
        // Horizontal CRT scanlines
        linePaint.strokeWidth = 1f * u
        linePaint.color = withAlpha(0xFFFFFFFF.toInt(), 0.045f)
        val step = (6f * u).coerceAtLeast(3f)
        var y = 0f
        while (y < vh) {
            canvas.drawLine(0f, y, vw, y, linePaint)
            y += step
        }
        // Slowly sweeping CRT refresh beam
        val sweepY = (((es * 0.18f) % 1f) + 1f) % 1f * vh
        accentPaint.color = withAlpha(phosphor, 0.08f + beat * 0.06f)
        canvas.drawRect(0f, sweepY - 14f * u, vw, sweepY + 14f * u, accentPaint)

        // Centered oscilloscope pulse bars + subtle standby tag
        drawPulseBars(canvas, cx, cy, u, es, beat, phosphor, accent)
        labelPaint.textSize = 9f * u
        labelPaint.color = withAlpha(phosphor, 0.55f + 0.25f * sin(es * 2.2f))
        canvas.drawText("SIGNAL // INSTRUMENTAL", cx, cy + 34f * u, labelPaint)
    }

    private fun drawBlueprintIdle(
        canvas: Canvas,
        vw: Float,
        vh: Float,
        cx: Float,
        cy: Float,
        u: Float,
        es: Float,
        beat: Float,
        ink: Int,
        accent: Int,
    ) {
        // Architectural drafting grid
        linePaint.strokeWidth = 0.8f * u
        linePaint.color = withAlpha(ink, 0.14f)
        val grid = (28f * u).coerceAtLeast(16f)
        var x = cx % grid
        while (x < vw) {
            canvas.drawLine(x, 0f, x, vh, linePaint)
            x += grid
        }
        var y = cy % grid
        while (y < vh) {
            canvas.drawLine(0f, y, vw, y, linePaint)
            y += grid
        }

        // Rotating drafting compass circle
        val r = min(vw, vh) * (0.16f + beat * 0.02f)
        linePaint.strokeWidth = 1.4f * u
        linePaint.color = withAlpha(ink, 0.45f)
        canvas.drawCircle(cx, cy, r, linePaint)
        val angle = es * 0.6f
        canvas.drawLine(
            cx - cos(angle) * r * 1.25f,
            cy - sin(angle) * r * 1.25f,
            cx + cos(angle) * r * 1.25f,
            cy + sin(angle) * r * 1.25f,
            linePaint,
        )
        drawPulseBars(canvas, cx, cy, u, es, beat, ink, accent)
    }

    private fun drawCrimsonRainIdle(
        canvas: Canvas,
        vw: Float,
        vh: Float,
        cx: Float,
        cy: Float,
        u: Float,
        es: Float,
        beat: Float,
        crimson: Int,
        ivory: Int,
    ) {
        // Soft atmospheric rain streaks
        linePaint.strokeWidth = 1.2f * u
        for (i in 0 until 18) {
            val seed = HashRand.f01(i * 97L + 13L)
            val rx = seed * vw
            val speed = 0.45f + HashRand.f01(i * 31L + 7L) * 0.45f
            val ry = ((((es * speed + seed) % 1.2f) + 1.2f) % 1.2f - 0.1f) * vh
            val len = (18f + seed * 22f) * u
            linePaint.color = withAlpha(ivory, 0.14f + beat * 0.10f)
            canvas.drawLine(rx, ry, rx - len * 0.12f, ry + len, linePaint)
        }
        // Warm crimson dome horizon ring
        val r = min(vw, vh) * (0.18f + 0.015f * sin(es * 1.0f) + beat * 0.025f)
        linePaint.strokeWidth = 2.0f * u
        linePaint.color = withAlpha(crimson, 0.58f + beat * 0.25f)
        canvas.drawCircle(cx, cy, r, linePaint)
        drawPulseBars(canvas, cx, cy, u, es, beat, crimson, ivory)
    }

    private fun drawGenericAmbientStage(
        canvas: Canvas,
        vw: Float,
        vh: Float,
        cx: Float,
        cy: Float,
        u: Float,
        es: Float,
        beat: Float,
        primary: Int,
        secondary: Int,
        isLightPaper: Boolean,
    ) {
        // Subtle breathing frame ring + animated 5-bar instrumental visualizer
        val r = min(vw, vh) * (0.15f + 0.012f * sin(es * 1.15f) + beat * 0.022f)
        linePaint.strokeWidth = 1.6f * u
        linePaint.color = withAlpha(primary, if (isLightPaper) 0.26f else 0.32f)
        canvas.drawCircle(cx, cy, r, linePaint)

        // Orbiting minimal dot on the ring
        val dotAngle = es * 1.05f
        accentPaint.color = withAlpha(secondary, 0.85f)
        canvas.drawCircle(cx + cos(dotAngle) * r, cy + sin(dotAngle) * r, 3.2f * u, accentPaint)

        drawPulseBars(canvas, cx, cy, u, es, beat, primary, secondary)
    }

    private fun drawPulseBars(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        u: Float,
        es: Float,
        beat: Float,
        primary: Int,
        secondary: Int,
    ) {
        val barCount = 5
        val barW = 4.2f * u
        val gap = 6.5f * u
        val totalW = barCount * barW + (barCount - 1) * gap
        val startX = cx - totalW * 0.5f
        for (i in 0 until barCount) {
            val phase = es * (2.2f + i * 0.35f) + i * (PI.toFloat() * 0.42f)
            val norm = 0.28f + 0.48f * (0.5f + 0.5f * sin(phase)) + beat * 0.24f
            val halfH = (6f + norm * 16f) * u
            val left = startX + i * (barW + gap)
            rect.set(left, cy - halfH, left + barW, cy + halfH)
            accentPaint.color = withAlpha(if (i % 2 == 0) primary else secondary, 0.82f)
            canvas.drawRoundRect(rect, barW * 0.5f, barW * 0.5f, accentPaint)
        }
    }

    private data class StagePalette(
        val bgArgb: Int,
        val primaryArgb: Int,
        val secondaryArgb: Int,
        val isLightPaper: Boolean,
        val opaqueBackdrop: Boolean,
    )

    private fun paletteFor(templateId: CaptionTemplateId): StagePalette = when (templateId) {
        CaptionTemplateId.RISOGRAPH_OVERPRINT -> StagePalette(0xFF141210.toInt(), 0xFF0096C7.toInt(), 0xFFE63946.toInt(), false, false)
        CaptionTemplateId.THERMAL_RECEIPT -> StagePalette(0xFF141310.toInt(), 0xFFE5E7EB.toInt(), 0xFF9CA3AF.toInt(), false, false)
        CaptionTemplateId.EDITORIAL_COLLAGE -> StagePalette(0xFF161412.toInt(), 0xFFF5E6CA.toInt(), 0xFFD97706.toInt(), false, true)
        CaptionTemplateId.DRAFTING_BLUEPRINT -> StagePalette(0xFF0D2847.toInt(), 0xFF93C5FD.toInt(), 0xFFE0F2FE.toInt(), false, false)
        CaptionTemplateId.RGB_MONITOR -> StagePalette(0xFF090D12.toInt(), 0xFF38BDF8.toInt(), 0xFFF43F5E.toInt(), false, false)
        CaptionTemplateId.CRIMSON_DOME_RAIN -> StagePalette(0xFF1A070B.toInt(), 0xFFE11D48.toInt(), 0xFFFDE68A.toInt(), false, true)
        CaptionTemplateId.CRIMSON_CUTOUT -> StagePalette(0xFF19080A.toInt(), 0xFFEF4444.toInt(), 0xFFFEF2F2.toInt(), false, true)
        CaptionTemplateId.SPLIT_FLAP_BOARD -> StagePalette(0xFF111318.toInt(), 0xFFF59E0B.toInt(), 0xFFE5E7EB.toInt(), false, false)
        CaptionTemplateId.CASSETTE_JCARD -> StagePalette(0xFF181612.toInt(), 0xFFFB923C.toInt(), 0xFFFDE68A.toInt(), false, false)
        CaptionTemplateId.TRANSIT_LED_STRIP -> StagePalette(0xFF0A0D0C.toInt(), 0xFF22C55E.toInt(), 0xFFFACC15.toInt(), false, false)
        CaptionTemplateId.GRUNGE_FLASH -> StagePalette(0xFF121010.toInt(), 0xFFEF4444.toInt(), 0xFFE5E7EB.toInt(), false, true)
        CaptionTemplateId.MISTY_WORD_STACK -> StagePalette(0xFF0E131B.toInt(), 0xFFCBD5E1.toInt(), 0xFF7DD3FC.toInt(), false, false)
        CaptionTemplateId.SPEECH_CADENCE_ESSAY -> StagePalette(0xFF141311.toInt(), 0xFFE7E5E4.toInt(), 0xFFD6D3D1.toInt(), false, false)
        CaptionTemplateId.REFRACT_GLASS_LYRIC -> StagePalette(0xFF0B1120.toInt(), 0xFF67E8F9.toInt(), 0xFFC084FC.toInt(), false, false)
        CaptionTemplateId.WIRE_DESK_DISPATCH -> StagePalette(0xFF111317.toInt(), 0xFFFBBF24.toInt(), 0xFFE2E8F0.toInt(), false, false)
        CaptionTemplateId.KINETIC_REDACT_REVEAL -> StagePalette(0xFF101012.toInt(), 0xFFF8FAFC.toInt(), 0xFFEF4444.toInt(), false, false)
        CaptionTemplateId.CHAPTER_INDEX_CARD -> StagePalette(0xFF171513.toInt(), 0xFFFDE68A.toInt(), 0xFFD6D3D1.toInt(), false, false)
        CaptionTemplateId.PULSE_WAVE_LYRIC -> StagePalette(0xFF0B0F1A.toInt(), 0xFF38BDF8.toInt(), 0xFFA855F7.toInt(), false, false)
        CaptionTemplateId.SHUTTER_DRAG_SERIF -> StagePalette(0xFF050A14.toInt(), 0xFFFFB443.toInt(), 0xFFE84838.toInt(), false, false)
        else -> StagePalette(0xFF0C0E14.toInt(), 0xFFE2E8F0.toInt(), 0xFF38BDF8.toInt(), false, false)
    }

    private fun withAlpha(argb: Int, alpha: Float): Int {
        val a = (SyncMath.clamp01(alpha) * 255f).toInt().coerceIn(0, 255)
        return (argb and 0x00FFFFFF) or (a shl 24)
    }
}
