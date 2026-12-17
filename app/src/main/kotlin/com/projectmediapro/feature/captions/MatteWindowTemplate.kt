package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

class MatteWindowTemplate : BaseLyricTemplate() {

    private val matte = OffscreenLayer()
    private val meshRenderer = ScultaMesh3DRenderer()
    private val wideBlack = Typeface.create("sans-serif-black", Typeface.BOLD)
    private val bgP = Paint()
    private val cutP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = wideBlack
        letterSpacing = 0.02f
        textScaleX = 1.04f
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val tintFillP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = wideBlack
        letterSpacing = 0.02f
        textScaleX = 1.04f
        style = Paint.Style.FILL
    }
    private val rimP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = wideBlack
        letterSpacing = 0.02f
        textScaleX = 1.04f
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val overP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val frameMaterial = ScultaMaterialStyle(
        baseArgb = 0xFF23262E.toInt(),
        accentArgb = 0xFFF5D89B.toInt(),
        metallic = 0.74f,
        roughness = 0.24f,
        edgeAlpha = 0.26f,
    )

    private val cameraRig = KineticCamera3D()
    private val camPose = MutableCameraPose3D()

    private var sizes = FloatArray(24)
    private var upperWords = Array(24) { "" }
    private var nWords = 0

    override fun onSize(w: Int, h: Int) {
        matte.ensure(w, h)
    }

    private fun baseFrameScalePx(): Float = min(vw * 0.46f, vh * 0.62f)

    private fun buildLayout(line: CaptionLine) {
        val count = line.words.size
        if (count > upperWords.size) {
            upperWords = Array(count) { "" }
            sizes = FloatArray(count)
        }
        nWords = count
        val baseFrame = baseFrameScalePx()
        val portalMaxW = min(vw * 0.66f, baseFrame * 1.12f)
        val base = min(if (vw >= vh) vh * 0.20f else vh * 0.13f, baseFrame * 0.56f)
        for (i in 0 until nWords) {
            val up = line.words[i].text.uppercase(Locale.ROOT)
            upperWords[i] = up
            sizes[i] = TextFit.fit(cutP, up, portalMaxW, base)
        }
    }

    fun draw(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        positionMs: Long,
        beatGlow: Float,
        line: CaptionLine?,
        playbackSpeed: Float = 1f,
        pacingMode: LyricsPacingMode = LyricsPacingMode.SPEECH,
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0 || line == null || line.words.isEmpty()) return false
        val resized = ensureViewport(widthPx, heightPx)
        val sp = SyncMath.speed(playbackSpeed)
        val beat = SyncMath.clamp01(beatGlow)
        val fade = SyncMath.exitFade(positionMs, line, pacingMode, sp)
        if (fade <= 0.001f) {
            return drawIdle(canvas, widthPx, heightPx, positionMs, beatGlow, playbackSpeed)
        }
        if (lineChanged(line) || resized) buildLayout(line)
        if (nWords == 0) return false

        var aw = 0
        for (i in 0 until nWords) if (positionMs >= line.words[i].startMs) aw = i
        val w = line.words[aw]
        val wp = SyncMath.wordProgress(positionMs, w)
        val effSec = SyncMath.effSec(positionMs, sp)

        CameraRigMath.evaluateInto(
            out = camPose,
            positionMs = positionMs,
            wordStartMs = w.startMs,
            wordDurationMs = SyncMath.wordDur(w),
            wordIndex = aw,
            lineSeed = line.startMs,
            beatGlow = beat,
            playbackSpeed = sp,
            pacingMode = pacingMode,
            unitPx = u,
            intensity = 0.85f,
        )

        var scale = when (pacingMode) {
            LyricsPacingMode.FAST -> SyncMath.lerp(0.95f, 1.06f, wp)
            LyricsPacingMode.MELODIC -> SyncMath.lerp(0.99f, 1.03f, wp)
            else -> SyncMath.lerp(0.98f, 1.04f, wp)
        }
        val climax = (aw == nWords - 1)
        var textAlpha = fade
        var climaxT = 0f
        if (climax && wp > 0.60f) {
            climaxT = SyncMath.easeInOutCubic((wp - 0.60f) / 0.40f)
            scale = SyncMath.lerp(scale, 1.38f, climaxT)
            textAlpha *= (1f - climaxT * 0.75f)
        }

        val mc = matte.ensure(vw, vh)
        matte.clear()
        val matteBackdropAlpha = SyncMath.lerp(0.58f, 0.94f, textAlpha)
        bgP.color = alphaOf(0xFF000000.toInt(), matteBackdropAlpha)
        mc.drawPaint(bgP)
        cutP.textSize = sizes[aw]
        val txt = upperWords[aw]
        val tw = cutP.measureText(txt)
        mc.save()
        cameraRig.applyToCanvas(mc, vw, vh, camPose, depthScale = 0.92f)
        mc.translate(vw * 0.5f, vh * 0.5f)
        mc.scale(scale, scale)
        // Punch transparent portal so bright underlying video shines through the letterforms
        mc.drawText(txt, -tw * 0.5f, cutP.textSize * 0.34f, cutP)
        // Luminous champagne fill + crisp ivory-gold rim so lyrics remain unmistakable on pure-black canvases
        tintFillP.textSize = cutP.textSize
        tintFillP.color = alphaOf(0xFFF8E7C2.toInt(), (0.44f + 0.14f * beat) * textAlpha)
        mc.drawText(txt, -tw * 0.5f, cutP.textSize * 0.34f, tintFillP)
        rimP.textSize = cutP.textSize
        rimP.strokeWidth = (2.0f + 0.8f * climaxT) * u
        rimP.color = alphaOf(0xFFFFF4DC.toInt(), 0.94f * textAlpha)
        mc.drawText(txt, -tw * 0.5f, cutP.textSize * 0.34f, rimP)
        mc.restore()
        overP.alpha = 255
        matte.bitmap?.let { canvas.drawBitmap(it, 0f, 0f, overP) }

        // Sculta 3D cinema matte-box aperture frame with anamorphic breathing & climax push-through zoom
        val degToRad = (PI / 180.0).toFloat()
        val exitDamp = SyncMath.smoothstep(fade)
        val frameScale = baseFrameScalePx() * SyncMath.lerp(1f, 1.24f, climaxT * exitDamp) * (1f + beat * 0.025f)
        frameMaterial.rimIntensity = 0.44f + beat * 0.24f + climaxT * 0.24f * exitDamp
        frameMaterial.overallAlpha = 0.94f
        frameMaterial.lightYawRad = 0.38f + sin(effSec * 0.65f) * 0.34f
        frameMaterial.lightPitchRad = 0.66f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.matteWindowFrame,
            cx = vw * 0.5f + camPose.panX * 0.35f * exitDamp,
            cy = vh * 0.5f + camPose.panY * 0.35f * exitDamp,
            scalePx = frameScale,
            yawRad = sin(effSec * 0.52f) * 0.18f + (camPose.yawY * degToRad * 0.45f * exitDamp).coerceIn(-0.18f, 0.18f),
            pitchRad = sin(effSec * 0.78f) * 0.10f + (camPose.pitchX * degToRad * 0.45f * exitDamp).coerceIn(-0.16f, 0.16f),
            rollRad = (camPose.rollZ * degToRad * 0.50f * exitDamp).coerceIn(-0.12f, 0.12f),
            material = frameMaterial,
            cameraZ = 4.2f,
            edgeStrokePx = 0.85f * u,
        )
        return true
    }

    /** Continuous 3D breathing aperture animation during instrumental gaps and pauses. */
    fun drawIdle(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        positionMs: Long,
        beatGlow: Float,
        playbackSpeed: Float = 1f,
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0) return false
        ensureViewport(widthPx, heightPx)
        val sp = SyncMath.speed(playbackSpeed)
        val beat = SyncMath.clamp01(beatGlow)
        val effSec = SyncMath.effSec(positionMs, sp)

        bgP.color = alphaOf(0xFF000000.toInt(), 0.58f)
        canvas.drawPaint(bgP)

        val breath = 1f + sin(effSec * 1.05f) * 0.03f + beat * 0.03f
        val frameScale = baseFrameScalePx() * breath
        frameMaterial.rimIntensity = 0.42f + beat * 0.28f
        frameMaterial.overallAlpha = 0.92f
        frameMaterial.lightYawRad = 0.38f + sin(effSec * 0.65f) * 0.42f
        frameMaterial.lightPitchRad = 0.66f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.matteWindowFrame,
            cx = vw * 0.5f,
            cy = vh * 0.5f,
            scalePx = frameScale,
            yawRad = sin(effSec * 0.52f) * 0.22f,
            pitchRad = sin(effSec * 0.78f) * 0.12f,
            rollRad = sin(effSec * 0.35f) * 0.04f,
            material = frameMaterial,
            cameraZ = 4.2f,
            edgeStrokePx = 0.85f * u,
        )
        return true
    }

    override fun release() {
        nWords = 0
        if (upperWords.size > 24) {
            upperWords = Array(24) { "" }
            sizes = FloatArray(24)
        } else {
            upperWords.fill("")
        }
        matte.release()
        resetBaseState()
    }
}
