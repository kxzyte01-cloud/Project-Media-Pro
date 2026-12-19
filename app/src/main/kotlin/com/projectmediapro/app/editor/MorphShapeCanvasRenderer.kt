package com.projectmediapro.app.editor

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.circle
import androidx.graphics.shapes.pill
import androidx.graphics.shapes.rectangle
import androidx.graphics.shapes.star
import androidx.graphics.shapes.toPath
import com.projectmediapro.core.model.MorphShapeConfig
import com.projectmediapro.core.model.MorphShapeEvaluator
import com.projectmediapro.core.model.MorphShapePreset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Shared 1:1 Android [Canvas] renderer for Morphing Vector Shapes powered by
 * `androidx.graphics:graphics-shapes:1.0.1` (`RoundedPolygon` + `Morph`).
 *
 * Used identically by Compose live preview (`EditorPreviewStage`, `EditorMorphShapeSheet`)
 * and Media3 `BitmapOverlay` export (`ExportOverlayCompositor`). Each instance owns reusable
 * [Path], [Matrix], and [Paint] buffers so preview and export threads never contend on mutable
 * draw state while sharing immutable cached [RoundedPolygon] and [Morph] instances.
 */
class MorphShapeCanvasRenderer {

    private val drawPath = Path()
    private val pathMatrix = Matrix()
    private var cachedGradient: LinearGradient? = null
    private var cachedGradRadius: Float = -1f
    private var cachedGradStartArgb: Int = 0
    private var cachedGradEndArgb: Int = 0

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val labelShadowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    fun drawMorphShape(
        canvas: Canvas,
        config: MorphShapeConfig,
        centerX: Float,
        centerY: Float,
        diameterPx: Float,
        elapsedMs: Long,
        durationMs: Long,
        opacity: Float = 1f,
        extraRotationDeg: Float = 0f,
        flipHorizontal: Boolean = false,
        flipVertical: Boolean = false,
    ) {
        val safeOpacity = opacity.coerceIn(0f, 1f)
        if (safeOpacity <= 0.005f || diameterPx <= 1f) return

        val clean = config.sanitized()
        val frame = MorphShapeEvaluator.evaluate(clean, elapsedMs, durationMs)
        val morph = getOrCreateMorph(clean.startShape, clean.endShape)

        val strokePx = clean.strokeWidthFraction * diameterPx
        // Inset radius slightly when stroked so stroke outer edge stays cleanly inside bounding box.
        val radius = ((diameterPx - strokePx) * 0.48f).coerceAtLeast(1f)

        drawPath.rewind()
        morph.toPath(progress = frame.progress, path = drawPath)
        pathMatrix.reset()
        pathMatrix.postScale(radius, radius)
        drawPath.transform(pathMatrix)

        val totalRotation = extraRotationDeg + frame.rotationDegrees

        canvas.save()
        canvas.translate(centerX, centerY)
        if (abs(totalRotation) > 0.01f) {
            canvas.rotate(totalRotation)
        }
        if (flipHorizontal || flipVertical) {
            canvas.scale(
                if (flipHorizontal) -1f else 1f,
                if (flipVertical) -1f else 1f,
            )
        }

        // 1. Soft vector drop shadow (canvas-consistent across hardware preview & software export)
        if (clean.shadowEnabled) {
            val shadowOff = (diameterPx * 0.032f).coerceIn(1.5f, 18f)
            shadowPaint.color = Color.BLACK
            shadowPaint.alpha = (88f * safeOpacity).roundToInt().coerceIn(0, 255)
            canvas.save()
            canvas.translate(shadowOff * 0.45f, shadowOff)
            canvas.drawPath(drawPath, shadowPaint)
            canvas.restore()
        }

        // 2. Solid or diagonal LinearGradient fill
        val fillArgb = clean.fillColorArgb.toInt()
        val fillAlpha = ((Color.alpha(fillArgb) / 255f) * safeOpacity * 255f).roundToInt().coerceIn(0, 255)
        val gradEnd = clean.gradientEndColorArgb
        if (gradEnd != null && gradEnd != clean.fillColorArgb) {
            val endArgb = gradEnd.toInt()
            val shader = if (
                cachedGradient != null &&
                abs(cachedGradRadius - radius) < 0.25f &&
                cachedGradStartArgb == fillArgb &&
                cachedGradEndArgb == endArgb
            ) {
                cachedGradient
            } else {
                LinearGradient(
                    -radius,
                    -radius,
                    radius,
                    radius,
                    fillArgb,
                    endArgb,
                    Shader.TileMode.CLAMP,
                ).also {
                    cachedGradient = it
                    cachedGradRadius = radius
                    cachedGradStartArgb = fillArgb
                    cachedGradEndArgb = endArgb
                }
            }
            fillPaint.shader = shader
            fillPaint.color = Color.WHITE
            fillPaint.alpha = fillAlpha
        } else {
            fillPaint.shader = null
            fillPaint.color = fillArgb
            fillPaint.alpha = fillAlpha
        }
        canvas.drawPath(drawPath, fillPaint)
        fillPaint.shader = null

        // 3. Optional crisp stroke outline
        if (strokePx > 0.5f) {
            val strokeArgb = clean.strokeColorArgb.toInt()
            strokePaint.strokeWidth = strokePx
            strokePaint.color = strokeArgb
            strokePaint.alpha = ((Color.alpha(strokeArgb) / 255f) * safeOpacity * 255f)
                .roundToInt()
                .coerceIn(0, 255)
            canvas.drawPath(drawPath, strokePaint)
        }

        // 4. Optional centered badge/sticker label (unflipped so badge text stays readable)
        if (clean.labelText.isNotEmpty() && radius >= 12f) {
            if (flipHorizontal || flipVertical) {
                canvas.scale(
                    if (flipHorizontal) -1f else 1f,
                    if (flipVertical) -1f else 1f,
                )
            }
            drawCenteredLabel(
                canvas = canvas,
                text = clean.labelText,
                labelColorArgb = clean.labelColorArgb.toInt(),
                radius = radius,
                opacity = safeOpacity,
                shadowEnabled = clean.shadowEnabled,
            )
        }

        canvas.restore()
    }

    private fun drawCenteredLabel(
        canvas: Canvas,
        text: String,
        labelColorArgb: Int,
        radius: Float,
        opacity: Float,
        shadowEnabled: Boolean,
    ) {
        val maxTextWidth = (radius * 1.38f).coerceAtLeast(4f)
        var textSize = (radius * 0.44f).coerceIn(4f, 120f)
        labelPaint.textSize = textSize
        val measured = labelPaint.measureText(text)
        if (measured > maxTextWidth && measured > 1f) {
            textSize = (textSize * (maxTextWidth / measured)).coerceAtLeast(4f)
            labelPaint.textSize = textSize
        }

        val fm = labelPaint.fontMetrics
        val baselineY = -(fm.ascent + fm.descent) * 0.5f
        val textAlpha = ((Color.alpha(labelColorArgb) / 255f) * opacity * 255f).roundToInt().coerceIn(0, 255)

        if (shadowEnabled) {
            labelShadowPaint.textSize = textSize
            labelShadowPaint.color = Color.BLACK
            labelShadowPaint.alpha = (110f * opacity).roundToInt().coerceIn(0, 255)
            val off = (textSize * 0.06f).coerceIn(1f, 4f)
            canvas.drawText(text, off, baselineY + off, labelShadowPaint)
        }

        labelPaint.color = labelColorArgb
        labelPaint.alpha = textAlpha
        canvas.drawText(text, 0f, baselineY, labelPaint)
    }

    companion object {
        private const val MAX_MORPH_CACHE_SIZE = 32
        private val polygonCache = HashMap<MorphShapePreset, RoundedPolygon>(16)
        private val morphCache = LinkedHashMap<Pair<MorphShapePreset, MorphShapePreset>, Morph>(
            MAX_MORPH_CACHE_SIZE,
            0.75f,
            true,
        )

        @Synchronized
        private fun getOrCreateMorph(start: MorphShapePreset, end: MorphShapePreset): Morph {
            val key = start to end
            morphCache[key]?.let { return it }
            val startPoly = polygonCache.getOrPut(start) { buildUnitPolygon(start) }
            val endPoly = polygonCache.getOrPut(end) { buildUnitPolygon(end) }
            val morph = Morph(start = startPoly, end = endPoly)
            if (morphCache.size >= MAX_MORPH_CACHE_SIZE) {
                val eldestKey = morphCache.entries.firstOrNull()?.key
                if (eldestKey != null) morphCache.remove(eldestKey)
            }
            morphCache[key] = morph
            return morph
        }

        private fun buildUnitPolygon(preset: MorphShapePreset): RoundedPolygon = when (preset) {
            MorphShapePreset.CIRCLE -> RoundedPolygon.circle(
                numVertices = 12,
                radius = 1f,
            )
            MorphShapePreset.SQUIRCLE -> RoundedPolygon.rectangle(
                width = 1.82f,
                height = 1.82f,
                rounding = CornerRounding(radius = 0.42f, smoothing = 0.65f),
            )
            MorphShapePreset.PILL -> RoundedPolygon.pill(
                width = 1.96f,
                height = 1.06f,
                smoothing = 0.15f,
            )
            MorphShapePreset.TRIANGLE -> {
                // Upright equilateral triangle with vertices at 270°, 30°, 150°.
                val verts = polarVertices(
                    1f to 270f,
                    1f to 30f,
                    1f to 150f,
                )
                RoundedPolygon(
                    vertices = verts,
                    rounding = CornerRounding(radius = 0.22f, smoothing = 0.25f),
                )
            }
            MorphShapePreset.DIAMOND -> RoundedPolygon(
                numVertices = 4,
                radius = 1f,
                rounding = CornerRounding(radius = 0.16f, smoothing = 0.2f),
            )
            MorphShapePreset.HEXAGON -> RoundedPolygon(
                numVertices = 6,
                radius = 1f,
                rounding = CornerRounding(radius = 0.2f, smoothing = 0.2f),
            )
            MorphShapePreset.STAR_4 -> RoundedPolygon.star(
                numVerticesPerRadius = 4,
                radius = 1f,
                innerRadius = 0.36f,
                rounding = CornerRounding(radius = 0.12f, smoothing = 0.2f),
                innerRounding = CornerRounding(radius = 0.16f, smoothing = 0.25f),
            )
            MorphShapePreset.STAR_5 -> RoundedPolygon.star(
                numVerticesPerRadius = 5,
                radius = 1f,
                innerRadius = 0.46f,
                rounding = CornerRounding(radius = 0.14f, smoothing = 0.2f),
                innerRounding = CornerRounding(radius = 0.12f, smoothing = 0.15f),
            )
            MorphShapePreset.SCALLOP -> RoundedPolygon.star(
                numVerticesPerRadius = 10,
                radius = 1f,
                innerRadius = 0.78f,
                rounding = CornerRounding(radius = 0.22f, smoothing = 0.35f),
                innerRounding = CornerRounding(radius = 0.18f, smoothing = 0.3f),
            )
            MorphShapePreset.SUNBURST -> RoundedPolygon.star(
                numVerticesPerRadius = 12,
                radius = 1f,
                innerRadius = 0.62f,
                rounding = CornerRounding(radius = 0.08f, smoothing = 0.1f),
                innerRounding = CornerRounding(radius = 0.08f, smoothing = 0.1f),
            )
            MorphShapePreset.CLOVER -> RoundedPolygon.star(
                numVerticesPerRadius = 4,
                radius = 1f,
                innerRadius = 0.56f,
                rounding = CornerRounding(radius = 0.42f, smoothing = 0.55f),
                innerRounding = CornerRounding(radius = 0.14f, smoothing = 0.25f),
            )
            MorphShapePreset.HEART -> {
                // Polar-coordinate heart polygon matching Android Developers graphics-shapes guide.
                val verts = polarVertices(
                    0.82f to 0f,
                    1.00f to 90f,
                    0.82f to 180f,
                    0.96f to 248f,
                    0.22f to 270f,
                    0.96f to 292f,
                )
                val roundNormal = CornerRounding(radius = 0.56f, smoothing = 0.15f)
                val roundSharp = CornerRounding.Unrounded
                RoundedPolygon(
                    vertices = verts,
                    perVertexRounding = listOf(
                        roundNormal,
                        roundSharp,
                        roundNormal,
                        roundNormal,
                        roundSharp,
                        roundNormal,
                    ),
                )
            }
        }

        private fun polarVertices(vararg radiusAndDeg: Pair<Float, Float>): FloatArray {
            val out = FloatArray(radiusAndDeg.size * 2)
            for (i in radiusAndDeg.indices) {
                val (r, deg) = radiusAndDeg[i]
                val rad = deg * PI / 180.0
                out[i * 2] = (r * cos(rad)).toFloat()
                out[i * 2 + 1] = (r * sin(rad)).toFloat()
            }
            return out
        }
    }
}
