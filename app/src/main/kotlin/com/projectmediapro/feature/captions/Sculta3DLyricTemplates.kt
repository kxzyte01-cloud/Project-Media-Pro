package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Four Sculta-powered 3D-animated kinetic lyric templates built from strictly watertight
 * (`WT=ok NM=0`) polyhedral meshes projected in real time onto [Canvas] via [ScultaMesh3DRenderer]:
 * 1. [VinylTurntable3DTemplate] - Tilted 3D LP platter spinning at 33.3 RPM with warm sleeve type.
 * 2. [ChromeMonolith3DTemplate] - Orbiting chamfered chrome aperture slab with parallax typography.
 * 3. [ClockworkGear3DTemplate]  - Dual counter-rotating meshed 3D involute spur gears with escapement ticks.
 * 4. [AnalogTape3DTemplate]     - 1/4-inch open-reel studio spool with wow/flutter & warm halation lyrics.
 *
 * All four templates are zero-allocation on steady-state frames, 100% deterministic from media
 * time, and render identically in live Compose preview, style picker cards, and Media3 MP4 export.
 */

// =================================================================================================
// 1. VINYL TURNTABLE 3D — 33.3 RPM spinning Sculta 3D LP platter + warm amber sleeve typography
// =================================================================================================
class VinylTurntable3DTemplate : BaseLyricTemplate() {

    private val meshRenderer = ScultaMesh3DRenderer()
    private val serifBold = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    private val monoNorm = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)

    private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = serifBold
        textAlign = Paint.Align.CENTER
    }
    private val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoNorm
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.08f
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val vinylMaterial = ScultaMaterialStyle(
        baseArgb = 0xFF232731.toInt(),
        accentArgb = 0xFFF59E0B.toInt(),
        metallic = 0.55f,
        roughness = 0.24f,
        edgeAlpha = 0f,
    )

    private var wordsText = Array(24) { "" }
    private var cueLabels = Array(24) { "" }
    private var nWords = 0
    private var cachedRpmLabel = "33.3 RPM // STEREO 3D"
    private var lastSpeed = -1f

    override fun release() {
        lastSpeed = -1f
        nWords = 0
        resetBaseState()
    }

    private fun buildLayout(line: CaptionLine) {
        val count = line.words.size
        if (count > wordsText.size) {
            wordsText = Array(count) { "" }
            cueLabels = Array(count) { "" }
        }
        nWords = count
        for (i in 0 until nWords) {
            wordsText[i] = line.words[i].text
        }
        for (i in 0 until nWords) {
            val prev = if (i > 0) wordsText[i - 1] else ""
            val next = if (i + 1 < nWords) wordsText[i + 1] else ""
            cueLabels[i] = when {
                prev.isNotEmpty() && next.isNotEmpty() -> "$prev  ·  $next"
                prev.isNotEmpty() -> prev
                else -> next
            }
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
        pacingMode: LyricsPacingMode = LyricsPacingMode.MELODIC,
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0 || line == null || line.words.isEmpty()) return false
        val resized = ensureViewport(widthPx, heightPx)
        val sp = SyncMath.speed(playbackSpeed)
        val beat = SyncMath.clamp01(beatGlow)
        val fade = SyncMath.exitFade(positionMs, line, pacingMode, sp)
        if (fade <= 0.001f) return drawIdle(canvas, widthPx, heightPx, positionMs, beatGlow, playbackSpeed)
        if (lineChanged(line) || resized) buildLayout(line)
        if (nWords == 0) return false

        if (sp != lastSpeed) {
            lastSpeed = sp
            cachedRpmLabel = String.format(Locale.US, "%.1f RPM // STEREO 3D", 33.3f * sp)
        }

        var activeIdx = 0
        for (i in 0 until nWords) {
            if (positionMs >= line.words[i].startMs) activeIdx = i
        }
        val activeWord = line.words[activeIdx]
        val entryDur = SyncMath.entryMs(SyncMath.wordDur(activeWord), pacingMode, sp)
        val rawT = SyncMath.clamp01((positionMs - activeWord.startMs) / max(1f, entryDur))
        val popSpring = SyncMath.damped(rawT, pacingMode.overshoot + 0.04f)
        val enterEase = SyncMath.easeOutCubic(rawT)

        val sec = (positionMs * 0.001f) * sp
        // 33.33 RPM = 0.5555 rev/sec = 3.49 rad/sec around local Z spindle
        val spinRad = sec * 3.4906585f
        val yawRad = sin(sec * 0.65f) * 0.24f
        val pitchRad = -1.04f + sin(sec * 1.15f) * 0.06f + (1f - enterEase) * 0.07f + beat * 0.05f

        val cx = vw * 0.50f
        val platterCy = vh * 0.64f
        val platterScale = min(vw * 0.34f, vh * 0.25f) * (1f + beat * 0.035f)

        // Subtle warm turntable under-shadow
        glowPaint.color = alphaOf(0xFF09090B.toInt(), 0.36f * fade)
        canvas.drawOval(
            cx - platterScale * 1.04f,
            platterCy + platterScale * 0.10f,
            cx + platterScale * 1.04f,
            platterCy + platterScale * 0.58f,
            glowPaint,
        )

        // Render real Sculta 3D vinyl platter mesh
        vinylMaterial.rimIntensity = 0.48f + beat * 0.20f
        vinylMaterial.overallAlpha = 0.96f
        vinylMaterial.lightYawRad = 0.45f + sin(sec * 0.9f) * 0.40f
        vinylMaterial.lightPitchRad = 0.72f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.vinylDisc,
            cx = cx,
            cy = platterCy,
            scalePx = platterScale,
            yawRad = yawRad,
            pitchRad = pitchRad,
            rollRad = spinRad,
            material = vinylMaterial,
            cameraZ = 4.0f,
            edgeStrokePx = 0f,
        )

        // Warm amber sleeve metadata above platter
        metaPaint.textSize = 9.5f * u
        metaPaint.color = alphaOf(0xFFF59E0B.toInt(), 0.88f * fade)
        val textCenterY = vh * 0.44f
        canvas.drawText(cachedRpmLabel, cx, textCenterY - 34f * u, metaPaint)

        // Active lyric word floating over the spinning 3D record
        val activeText = wordsText[activeIdx]
        val maxWordW = vw * 0.82f
        val fittedSize = TextFit.fit(wordPaint, activeText, maxWordW, 42f * u)
        val scale = SyncMath.lerp(0.92f, 1.0f + beat * 0.045f, popSpring)
        val liftY = (1f - enterEase) * 12f * u

        canvas.save()
        canvas.translate(cx, textCenterY + liftY)
        canvas.scale(scale, scale)

        // Crisp dark legibility shadow behind ivory serif type
        wordPaint.color = alphaOf(0xFF09090B.toInt(), 0.72f * fade)
        canvas.drawText(activeText, 2f * u, fittedSize * 0.34f + 3f * u, wordPaint)

        wordPaint.color = alphaOf(0xFFFFFBEB.toInt(), 0.98f * fade)
        canvas.drawText(activeText, 0f, fittedSize * 0.34f, wordPaint)
        canvas.restore()

        // Neighboring context line (pre-computed per active index, zero per-frame string alloc)
        val cue = cueLabels[activeIdx]
        if (cue.isNotEmpty()) {
            metaPaint.color = alphaOf(0xFFFDE68A.toInt(), 0.62f * fade)
            TextFit.fit(metaPaint, cue, vw * 0.78f, 11.5f * u)
            canvas.drawText(cue, cx, textCenterY + 26f * u, metaPaint)
        }

        // Thin amber progress needle bar under metadata
        val lineProgress = SyncMath.clamp01(
            (positionMs - line.startMs).toFloat() / max(1f, (line.endMs - line.startMs).toFloat()),
        )
        val barW = min(vw * 0.44f, 160f * u)
        val barY = textCenterY - 24f * u
        rulePaint.strokeWidth = 1.6f * u
        rulePaint.color = alphaOf(0xFFFDE68A.toInt(), 0.26f * fade)
        canvas.drawLine(cx - barW * 0.5f, barY, cx + barW * 0.5f, barY, rulePaint)
        rulePaint.color = alphaOf(0xFFF59E0B.toInt(), 0.92f * fade)
        canvas.drawLine(cx - barW * 0.5f, barY, cx - barW * 0.5f + barW * lineProgress, barY, rulePaint)

        return true
    }

    /** Keeps the 3D vinyl LP platter spinning smoothly during instrumental pauses. */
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
        val sec = (positionMs * 0.001f) * sp
        val spinRad = sec * 3.4906585f
        val yawRad = sin(sec * 0.65f) * 0.24f
        val pitchRad = -1.04f + sin(sec * 1.15f) * 0.06f + beat * 0.05f

        val cx = vw * 0.50f
        val platterCy = vh * 0.64f
        val platterScale = min(vw * 0.34f, vh * 0.25f) * (1f + beat * 0.035f)

        glowPaint.color = alphaOf(0xFF09090B.toInt(), 0.36f)
        canvas.drawOval(
            cx - platterScale * 1.04f,
            platterCy + platterScale * 0.10f,
            cx + platterScale * 1.04f,
            platterCy + platterScale * 0.58f,
            glowPaint,
        )

        vinylMaterial.rimIntensity = 0.46f + beat * 0.22f
        vinylMaterial.overallAlpha = 0.96f
        vinylMaterial.lightYawRad = 0.45f + sin(sec * 0.9f) * 0.40f
        vinylMaterial.lightPitchRad = 0.72f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.vinylDisc,
            cx = cx,
            cy = platterCy,
            scalePx = platterScale,
            yawRad = yawRad,
            pitchRad = pitchRad,
            rollRad = spinRad,
            material = vinylMaterial,
            cameraZ = 4.0f,
            edgeStrokePx = 0f,
        )

        metaPaint.textSize = 9.5f * u
        metaPaint.color = alphaOf(0xFFF59E0B.toInt(), 0.65f + 0.20f * sin(sec * 2.0f))
        canvas.drawText("33.3 RPM // INSTRUMENTAL", cx, platterCy - platterScale * 0.85f, metaPaint)
        return true
    }
}

// =================================================================================================
// 2. CHROME MONOLITH 3D — Orbiting chamfered Sculta 3D chrome aperture + parallax editorial type
// =================================================================================================
class ChromeMonolith3DTemplate : BaseLyricTemplate() {

    private val meshRenderer = ScultaMesh3DRenderer()
    private val sansBlack = Typeface.create("sans-serif-black", Typeface.NORMAL)
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = sansBlack
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.04f
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoBold
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.08f
    }
    private val chromeMaterial = ScultaMaterialStyle(
        baseArgb = 0xFFB8C6D8.toInt(),
        accentArgb = 0xFF38BDF8.toInt(),
        metallic = 0.92f,
        roughness = 0.16f,
        edgeAlpha = 0.34f,
    )

    private var upperWords = Array(24) { "" }
    private var frameBadges = Array(24) { "" }
    private var nWords = 0

    override fun release() {
        nWords = 0
        resetBaseState()
    }

    private fun buildLayout(line: CaptionLine) {
        val count = line.words.size
        if (count > upperWords.size) {
            upperWords = Array(count) { "" }
            frameBadges = Array(count) { "" }
        }
        nWords = count
        for (i in 0 until nWords) {
            upperWords[i] = line.words[i].text.uppercase(Locale.ROOT)
            frameBadges[i] = String.format(Locale.US, "FRAME %02d / %02d", i + 1, nWords)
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
        pacingMode: LyricsPacingMode = LyricsPacingMode.MELODIC,
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0 || line == null || line.words.isEmpty()) return false
        val resized = ensureViewport(widthPx, heightPx)
        val sp = SyncMath.speed(playbackSpeed)
        val beat = SyncMath.clamp01(beatGlow)
        val fade = SyncMath.exitFade(positionMs, line, pacingMode, sp)
        if (fade <= 0.001f) return drawIdle(canvas, widthPx, heightPx, positionMs, beatGlow, playbackSpeed)
        if (lineChanged(line) || resized) buildLayout(line)
        if (nWords == 0) return false

        var activeIdx = 0
        for (i in 0 until nWords) {
            if (positionMs >= line.words[i].startMs) activeIdx = i
        }
        val activeWord = line.words[activeIdx]
        val entryDur = SyncMath.entryMs(SyncMath.wordDur(activeWord), pacingMode, sp)
        val rawT = SyncMath.clamp01((positionMs - activeWord.startMs) / max(1f, entryDur))
        val kick = 1f - SyncMath.easeOutQuart(rawT)
        val popSpring = SyncMath.damped(rawT, pacingMode.overshoot + 0.05f)

        val sec = (positionMs * 0.001f) * sp
        // Smooth sculptural orbit with word-hit impulse kick
        val yawRad = sin(sec * 0.95f) * 0.34f + kick * (if (activeIdx % 2 == 0) 0.16f else -0.16f)
        val pitchRad = cos(sec * 0.72f) * 0.22f - kick * 0.10f
        val rollRad = sin(sec * 0.55f) * 0.06f

        val cx = vw * 0.50f
        val cy = vh * 0.52f
        val meshScale = min(vw * 0.38f, vh * 0.30f) * (1f + beat * 0.04f)

        // Render real Sculta 3D chamfered chrome aperture monolith
        chromeMaterial.rimIntensity = 0.55f + beat * 0.25f
        chromeMaterial.overallAlpha = 0.94f
        chromeMaterial.lightYawRad = sec * 1.4f
        chromeMaterial.lightPitchRad = 0.58f + sin(sec * 0.8f) * 0.25f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.chromeMonolith,
            cx = cx,
            cy = cy,
            scalePx = meshScale,
            yawRad = yawRad,
            pitchRad = pitchRad,
            rollRad = rollRad,
            material = chromeMaterial,
            cameraZ = 4.4f,
            edgeStrokePx = max(0.85f, 0.95f * u),
        )

        // Parallax-locked active word sized to stay cleanly inside the inner aperture at peak yaw
        val parallaxX = sin(yawRad) * 12f * u
        val parallaxY = -sin(pitchRad) * 10f * u
        val activeText = upperWords[activeIdx]
        val apertureTextW = min(vw * 0.68f, meshScale * 1.26f)
        val fittedSize = TextFit.fit(wordPaint, activeText, apertureTextW, 38f * u)
        val scale = SyncMath.lerp(0.90f, 1.0f + beat * 0.04f, popSpring)

        canvas.save()
        canvas.translate(cx + parallaxX, cy + parallaxY)
        canvas.rotate(rollRad * (180f / PI.toFloat()) * 0.45f)
        canvas.scale(scale, scale)

        // Deep graphite depth shadow
        wordPaint.color = alphaOf(0xFF020617.toInt(), 0.78f * fade)
        canvas.drawText(activeText, 2.2f * u, fittedSize * 0.34f + 3.2f * u, wordPaint)

        // Pure silver-white hero ink
        wordPaint.color = alphaOf(0xFFF8FAFCL.toInt(), 0.99f * fade)
        canvas.drawText(activeText, 0f, fittedSize * 0.34f, wordPaint)
        canvas.restore()

        // Word index badge below aperture
        subPaint.textSize = 9.5f * u
        subPaint.color = alphaOf(0xFF7DD3FCL.toInt(), 0.85f * fade)
        canvas.drawText(
            frameBadges[activeIdx],
            cx + parallaxX * 0.5f,
            cy + meshScale * 0.74f,
            subPaint,
        )
        return true
    }

    /** Keeps the 3D chamfered chrome monolith orbiting smoothly during instrumental pauses. */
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
        val sec = (positionMs * 0.001f) * sp

        val yawRad = sin(sec * 0.85f) * 0.42f
        val pitchRad = cos(sec * 0.65f) * 0.26f
        val rollRad = sin(sec * 0.48f) * 0.08f
        val cx = vw * 0.50f
        val cy = vh * 0.52f
        val meshScale = min(vw * 0.38f, vh * 0.30f) * (1f + sin(sec * 1.1f) * 0.025f + beat * 0.045f)

        chromeMaterial.rimIntensity = 0.52f + beat * 0.28f
        chromeMaterial.overallAlpha = 0.94f
        chromeMaterial.lightYawRad = sec * 1.3f
        chromeMaterial.lightPitchRad = 0.58f + sin(sec * 0.8f) * 0.25f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.chromeMonolith,
            cx = cx,
            cy = cy,
            scalePx = meshScale,
            yawRad = yawRad,
            pitchRad = pitchRad,
            rollRad = rollRad,
            material = chromeMaterial,
            cameraZ = 4.4f,
            edgeStrokePx = max(0.85f, 0.95f * u),
        )

        subPaint.textSize = 9.5f * u
        subPaint.color = alphaOf(0xFF7DD3FC.toInt(), 0.58f + 0.22f * sin(sec * 2.0f))
        canvas.drawText("ORBIT // INSTRUMENTAL", cx, cy + meshScale * 0.74f, subPaint)
        return true
    }
}

// =================================================================================================
// 3. CLOCKWORK GEAR 3D — Dual counter-rotating meshed Sculta 3D spur gears + escapement typography
// =================================================================================================
class ClockworkGear3DTemplate : BaseLyricTemplate() {

    private val meshRenderer = ScultaMesh3DRenderer()
    private val condensedBold = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = condensedBold
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.03f
    }
    private val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoBold
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.07f
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val pillRect = RectF()

    private val steelMaterial = ScultaMaterialStyle(
        baseArgb = 0xFF64748B.toInt(),
        accentArgb = 0xFFE2E8F0.toInt(),
        metallic = 0.88f,
        roughness = 0.24f,
        edgeAlpha = 0f,
        rimIntensity = 0.42f,
        lightYawRad = -0.65f,
        lightPitchRad = 0.75f,
    )
    private val brassMaterial = ScultaMaterialStyle(
        baseArgb = 0xFFD4A24C.toInt(),
        accentArgb = 0xFFFEF08A.toInt(),
        metallic = 0.90f,
        roughness = 0.22f,
        edgeAlpha = 0f,
        lightPitchRad = 0.72f,
    )

    private var upperWords = Array(24) { "" }
    private var stepBadges = Array(24) { "" }
    private var nWords = 0

    override fun release() {
        nWords = 0
        resetBaseState()
    }

    private fun buildLayout(line: CaptionLine) {
        val count = line.words.size
        if (count > upperWords.size) {
            upperWords = Array(count) { "" }
            stepBadges = Array(count) { "" }
        }
        nWords = count
        for (i in 0 until nWords) {
            upperWords[i] = line.words[i].text.uppercase(Locale.ROOT)
            stepBadges[i] = String.format(Locale.US, "GEAR 12T // STEP %02d", i + 1)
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
        pacingMode: LyricsPacingMode = LyricsPacingMode.FAST,
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0 || line == null || line.words.isEmpty()) return false
        val resized = ensureViewport(widthPx, heightPx)
        val sp = SyncMath.speed(playbackSpeed)
        val beat = SyncMath.clamp01(beatGlow)
        val fade = SyncMath.exitFade(positionMs, line, pacingMode, sp)
        if (fade <= 0.001f) return drawIdle(canvas, widthPx, heightPx, positionMs, beatGlow, playbackSpeed)
        if (lineChanged(line) || resized) buildLayout(line)
        if (nWords == 0) return false

        var activeIdx = 0
        for (i in 0 until nWords) {
            if (positionMs >= line.words[i].startMs) activeIdx = i
        }
        val activeWord = line.words[activeIdx]
        val entryDur = SyncMath.entryMs(SyncMath.wordDur(activeWord), pacingMode, sp)
        val rawT = SyncMath.clamp01((positionMs - activeWord.startMs) / max(1f, entryDur))
        val escapementTick = SyncMath.damped(rawT, pacingMode.overshoot + 0.06f)

        val sec = (positionMs * 0.001f) * sp
        // 12-tooth gear: each word advances by exactly 1 tooth pitch (30 deg = PI/6) with spring overshoot
        val toothPitchRad = PI.toFloat() / 6f
        val primaryRoll = (activeIdx - 1f + escapementTick) * toothPitchRad + sec * 0.35f
        // Counter-rotating meshed second gear (half-tooth phase offset so teeth interlock)
        val secondaryRoll = -primaryRoll + (toothPitchRad * 0.5f)

        val yawRad = 0.24f + sin(sec * 0.7f) * 0.08f
        val pitchRad = -0.34f + cos(sec * 0.85f) * 0.06f + beat * 0.04f

        val cx = vw * 0.50f
        val cy = vh * 0.54f
        val primaryScale = min(vw * 0.23f, vh * 0.20f) * (1f + beat * 0.03f)
        val secondaryScale = primaryScale * 0.78f

        // 1. Secondary counter-rotating steel pinion (upper-right)
        steelMaterial.overallAlpha = 0.86f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.mechGear,
            cx = cx + primaryScale * 1.18f,
            cy = cy - primaryScale * 0.62f,
            scalePx = secondaryScale,
            yawRad = yawRad,
            pitchRad = pitchRad,
            rollRad = secondaryRoll,
            material = steelMaterial,
            cameraZ = 4.6f,
            edgeStrokePx = 0f,
        )

        // 2. Primary brass involute spur gear (lower-left)
        brassMaterial.rimIntensity = 0.50f + beat * 0.22f
        brassMaterial.overallAlpha = 0.95f
        brassMaterial.lightYawRad = 0.55f + sin(sec * 0.8f) * 0.3f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.mechGear,
            cx = cx - primaryScale * 0.46f,
            cy = cy + primaryScale * 0.22f,
            scalePx = primaryScale,
            yawRad = yawRad,
            pitchRad = pitchRad,
            rollRad = primaryRoll,
            material = brassMaterial,
            cameraZ = 4.6f,
            edgeStrokePx = 0f,
        )

        // 3. Precision industrial lyric plate anchored across the gear train
        val activeText = upperWords[activeIdx]
        val fittedSize = TextFit.fit(wordPaint, activeText, vw * 0.76f, 40f * u)
        val textW = wordPaint.measureText(activeText)
        val padX = 18f * u
        val padY = 10f * u
        val plateY = vh * 0.50f
        val popScale = SyncMath.lerp(0.94f, 1.0f + beat * 0.04f, escapementTick)

        canvas.save()
        canvas.translate(cx, plateY)
        canvas.scale(popScale, popScale)

        pillRect.set(
            -textW * 0.5f - padX,
            -fittedSize * 0.58f - padY,
            textW * 0.5f + padX,
            fittedSize * 0.42f + padY,
        )
        pillPaint.color = alphaOf(0xFF0F172A.toInt(), 0.78f * fade)
        canvas.drawRoundRect(pillRect, 6f * u, 6f * u, pillPaint)

        pillBorder.strokeWidth = 1.6f * u
        pillBorder.color = alphaOf(0xFFF59E0B.toInt(), 0.88f * fade)
        canvas.drawRoundRect(pillRect, 6f * u, 6f * u, pillBorder)

        wordPaint.color = alphaOf(0xFFFFFBEB.toInt(), 0.99f * fade)
        canvas.drawText(activeText, 0f, fittedSize * 0.28f, wordPaint)
        canvas.restore()

        // Escapement tooth counter above plate
        metaPaint.textSize = 9.5f * u
        metaPaint.color = alphaOf(0xFFFCD34D.toInt(), 0.86f * fade)
        canvas.drawText(
            stepBadges[activeIdx],
            cx,
            plateY - fittedSize * 0.65f - 18f * u,
            metaPaint,
        )
        return true
    }

    /** Keeps both meshed 3D spur gears counter-rotating smoothly during instrumental pauses. */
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
        val sec = (positionMs * 0.001f) * sp
        val toothPitchRad = PI.toFloat() / 6f
        val primaryRoll = sec * 0.35f
        val secondaryRoll = -primaryRoll + (toothPitchRad * 0.5f)
        val yawRad = 0.24f + sin(sec * 0.7f) * 0.08f
        val pitchRad = -0.34f + cos(sec * 0.85f) * 0.06f + beat * 0.04f

        val cx = vw * 0.50f
        val cy = vh * 0.54f
        val primaryScale = min(vw * 0.23f, vh * 0.20f) * (1f + beat * 0.03f)
        val secondaryScale = primaryScale * 0.78f

        steelMaterial.overallAlpha = 0.86f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.mechGear,
            cx = cx + primaryScale * 1.18f,
            cy = cy - primaryScale * 0.62f,
            scalePx = secondaryScale,
            yawRad = yawRad,
            pitchRad = pitchRad,
            rollRad = secondaryRoll,
            material = steelMaterial,
            cameraZ = 4.6f,
            edgeStrokePx = 0f,
        )

        brassMaterial.rimIntensity = 0.48f + beat * 0.24f
        brassMaterial.overallAlpha = 0.95f
        brassMaterial.lightYawRad = 0.55f + sin(sec * 0.8f) * 0.3f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.mechGear,
            cx = cx - primaryScale * 0.46f,
            cy = cy + primaryScale * 0.22f,
            scalePx = primaryScale,
            yawRad = yawRad,
            pitchRad = pitchRad,
            rollRad = primaryRoll,
            material = brassMaterial,
            cameraZ = 4.6f,
            edgeStrokePx = 0f,
        )

        metaPaint.textSize = 9.5f * u
        metaPaint.color = alphaOf(0xFFFCD34D.toInt(), 0.60f + 0.20f * sin(sec * 2.0f))
        canvas.drawText("GEAR 12T // INSTRUMENTAL", cx, cy - primaryScale * 1.15f, metaPaint)
        return true
    }
}


// =================================================================================================
// 4. ANALOG TAPE 3D — 1/4-inch open-reel studio tape spool with wow/flutter & warm halation lyrics
// =================================================================================================
class AnalogTape3DTemplate : BaseLyricTemplate() {

    private val meshRenderer = ScultaMesh3DRenderer()
    private val sansMed = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val monoNorm = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)

    private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = sansMed
        textAlign = Paint.Align.LEFT
        letterSpacing = 0.03f
    }
    private val halationPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = sansMed
        textAlign = Paint.Align.LEFT
        letterSpacing = 0.03f
    }
    private val shadowTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = sansMed
        textAlign = Paint.Align.LEFT
        letterSpacing = 0.03f
    }
    private val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoNorm
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.08f
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val spoolMaterial = ScultaMaterialStyle(
        baseArgb = 0xFFD6CFC2.toInt(),
        accentArgb = 0xFFFF7A45.toInt(),
        metallic = 0.72f,
        roughness = 0.24f,
        edgeAlpha = 0.14f,
    )

    private var wordsText = Array(24) { "" }
    private var wordWidths = FloatArray(24)
    private var tapeCounters = Array(24) { "" }
    private var nWords = 0

    private fun buildLayout(line: CaptionLine) {
        val count = line.words.size
        if (count > wordsText.size) {
            wordsText = Array(count) { "" }
            wordWidths = FloatArray(count)
            tapeCounters = Array(count) { "" }
        }
        nWords = count
        for (i in 0 until nWords) {
            wordsText[i] = line.words[i].text
            tapeCounters[i] = String.format(Locale.US, "15 IPS // REEL %02d", (i + 1) % 100)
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
        if (fade <= 0.001f) return drawIdle(canvas, widthPx, heightPx, positionMs, beatGlow, playbackSpeed)
        if (lineChanged(line) || resized) buildLayout(line)
        if (nWords == 0) return false

        var activeIdx = 0
        for (i in 0 until nWords) {
            if (positionMs >= line.words[i].startMs) activeIdx = i
        }
        val activeWord = line.words[activeIdx]
        val entryDur = SyncMath.entryMs(SyncMath.wordDur(activeWord), pacingMode, sp)
        val rawT = SyncMath.clamp01((positionMs - activeWord.startMs) / max(1f, entryDur))
        val snapT = SyncMath.easeOutCubic(rawT)
        val effSec = SyncMath.effSec(positionMs, sp)
        val lineP = SyncMath.lineProgress(positionMs, line)



        // Sub-1.5px vertical & subtle horizontal analog tape-tracking jitter on word change
        val jitterEnv = (1f - rawT).coerceIn(0f, 1f)
        val jitterSeed = line.startMs + activeIdx * 73L
        val jitterX = (HashRand.f01(jitterSeed) - 0.5f) * 1.4f * u * jitterEnv
        val jitterY = (HashRand.f01(jitterSeed + 19L) - 0.5f) * 2.6f * u * jitterEnv

        // Lyric baseline positioned cleanly in lower-center so the 3D open-reel spool commands upper stage
        val textCenterY = (vh * 0.73f + jitterY).coerceIn(vh * 0.52f, max(vh * 0.52f, vh - 34f * u))

        // Sculta 3D 1/4-inch open-reel studio spool with analog wow/flutter spin + word-change pitch tick
        val rawSpoolScale = min(vw * 0.25f, vh * 0.19f) * (1f + beat * 0.045f)
        val maxSpoolScale = ((textCenterY - 38f * u) / 2.05f).coerceAtLeast(1f)
        val spoolScale = min(rawSpoolScale, maxSpoolScale)
        val spoolCx = vw * 0.5f + jitterX * 0.6f
        val spoolCy = (textCenterY - 34f * u - spoolScale * 1.05f).coerceAtLeast(spoolScale * 1.02f)

        // Warm analog halation aura behind the spool
        glowPaint.color = alphaOf(0xFFFF7A45.toInt(), (0.14f + beat * 0.10f) * fade)
        canvas.drawCircle(spoolCx, spoolCy, spoolScale * 1.12f, glowPaint)
        glowPaint.color = alphaOf(0xFF1A0E05.toInt(), 0.30f * fade)
        canvas.drawOval(
            spoolCx - spoolScale * 0.90f,
            spoolCy + spoolScale * 0.44f,
            spoolCx + spoolScale * 0.90f,
            spoolCy + spoolScale * 0.68f,
            glowPaint,
        )

        // Analog transport wow & flutter speed modulation + subtle capstan tilt
        val wowFlutter = sin(effSec * 2.7f) * 0.22f + sin(effSec * 6.3f) * 0.045f
        val spoolSpinRad = effSec * 2.15f + wowFlutter
        val trackTick = sin(rawT * PI.toFloat()) * 0.14f
        spoolMaterial.rimIntensity = 0.46f + beat * 0.26f
        spoolMaterial.overallAlpha = 0.96f
        spoolMaterial.lightYawRad = 0.45f + sin(effSec * 0.85f) * 0.32f
        spoolMaterial.lightPitchRad = 0.68f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.analogTapeReel,
            cx = spoolCx,
            cy = spoolCy,
            scalePx = spoolScale,
            yawRad = sin(effSec * 0.60f) * 0.30f,
            pitchRad = -0.58f + trackTick + beat * 0.05f,
            rollRad = spoolSpinRad,
            material = spoolMaterial,
            cameraZ = 4.2f,
            edgeStrokePx = 0.75f * u,
        )

        // Tape transport status micro-label directly beneath spool
        metaPaint.textSize = 9.5f * u
        metaPaint.color = alphaOf(0xFFFFB38A.toInt(), 0.78f * fade)
        canvas.drawText(tapeCounters[activeIdx], vw * 0.5f, textCenterY - 22f * u, metaPaint)

        // Warm film-cream horizontal lyric strip with orange halation bloom on active word
        val maxStripW = max(48f * u, vw * 0.88f)
        val baseTextSize = (min(vw, vh) * 0.060f).coerceIn(14f * u, 30f * u)
        wordPaint.textSize = baseTextSize
        val spaceW = baseTextSize * 0.32f

        for (i in 0 until nWords) {
            wordWidths[i] = wordPaint.measureText(wordsText[i])
        }
        var winStart = activeIdx
        var winEnd = activeIdx
        var usedW = wordWidths[activeIdx]
        while (true) {
            var expanded = false
            if (winStart > 0 && usedW + spaceW + wordWidths[winStart - 1] <= maxStripW) {
                winStart--
                usedW += spaceW + wordWidths[winStart]
                expanded = true
            }
            if (winEnd + 1 < nWords && usedW + spaceW + wordWidths[winEnd + 1] <= maxStripW) {
                winEnd++
                usedW += spaceW + wordWidths[winEnd]
                expanded = true
            }
            if (!expanded) break
        }
        if (winStart == winEnd && wordWidths[activeIdx] > maxStripW) {
            val fitted = TextFit.fit(wordPaint, wordsText[activeIdx], maxStripW, baseTextSize)
            wordPaint.textSize = fitted
            wordWidths[activeIdx] = wordPaint.measureText(wordsText[activeIdx])
            usedW = wordWidths[activeIdx]
        }

        val activeTextSize = wordPaint.textSize
        halationPaint.textSize = activeTextSize
        shadowTextPaint.textSize = activeTextSize
        val baselineY = textCenterY + activeTextSize * 0.34f
        var cursorX = (vw - usedW) * 0.5f + jitterX

        for (i in winStart..winEnd) {
            val wText = wordsText[i]
            val wWidth = wordWidths[i]
            val isActive = i == activeIdx
            val isPast = i < activeIdx

            if (isActive) {
                val popScale = SyncMath.lerp(0.97f, 1.10f + beat * 0.03f, snapT)
                val cx = cursorX + wWidth * 0.5f
                canvas.save()
                canvas.translate(cx, textCenterY)
                canvas.scale(popScale, popScale)
                canvas.translate(-cx, -textCenterY)

                // Dark warm drop shadow + orange film halation offsets
                shadowTextPaint.color = alphaOf(0xFF1A0E05.toInt(), 0.62f * fade)
                canvas.drawText(wText, cursorX, baselineY + activeTextSize * 0.045f, shadowTextPaint)

                halationPaint.color = alphaOf(0xFFFF7A45.toInt(), (0.44f + beat * 0.22f) * fade)
                val haloOff = 1.6f * u
                canvas.drawText(wText, cursorX - haloOff, baselineY, halationPaint)
                canvas.drawText(wText, cursorX + haloOff, baselineY, halationPaint)

                wordPaint.color = alphaOf(0xFFFFF7E6.toInt(), 0.99f * fade)
                canvas.drawText(wText, cursorX, baselineY, wordPaint)
                canvas.restore()
            } else {
                val alpha = (if (isPast) 0.88f else 0.46f) * fade
                shadowTextPaint.color = alphaOf(0xFF1A0E05.toInt(), 0.48f * alpha)
                canvas.drawText(wText, cursorX, baselineY + activeTextSize * 0.035f, shadowTextPaint)
                wordPaint.color = alphaOf(if (isPast) 0xFFFFF7E6.toInt() else 0xFFFFB38A.toInt(), alpha)
                canvas.drawText(wText, cursorX, baselineY, wordPaint)
            }
            cursorX += wWidth + spaceW
        }

        // Minimal magnetic tape progress bar below lyrics
        val railW = min(vw * 0.56f, 220f * u)
        val railLeft = (vw - railW) * 0.5f
        val railTop = textCenterY + activeTextSize * 0.68f
        if (railTop + 3f * u < vh - 4f * u) {
            railPaint.color = alphaOf(0xFFFFF7E6.toInt(), 0.18f * fade)
            canvas.drawRect(railLeft, railTop, railLeft + railW, railTop + 2.5f * u, railPaint)
            railPaint.color = alphaOf(0xFFFF7A45.toInt(), (0.86f + beat * 0.14f) * fade)
            canvas.drawRect(railLeft, railTop, railLeft + railW * lineP, railTop + 2.5f * u, railPaint)
        }

        return true
    }


    /** Keeps the 3D open-reel studio spool turning smoothly during instrumental pauses. */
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

        val textCenterY = (vh * 0.73f).coerceIn(vh * 0.52f, max(vh * 0.52f, vh - 34f * u))
        val rawSpoolScale = min(vw * 0.25f, vh * 0.19f) * (1f + beat * 0.045f)
        val maxSpoolScale = ((textCenterY - 38f * u) / 2.05f).coerceAtLeast(1f)
        val spoolScale = min(rawSpoolScale, maxSpoolScale)
        val spoolCx = vw * 0.5f
        val spoolCy = (textCenterY - 34f * u - spoolScale * 1.05f).coerceAtLeast(spoolScale * 1.02f)

        glowPaint.color = alphaOf(0xFFFF7A45.toInt(), 0.14f + beat * 0.10f)
        canvas.drawCircle(spoolCx, spoolCy, spoolScale * 1.12f, glowPaint)
        glowPaint.color = alphaOf(0xFF1A0E05.toInt(), 0.30f)
        canvas.drawOval(
            spoolCx - spoolScale * 0.90f,
            spoolCy + spoolScale * 0.44f,
            spoolCx + spoolScale * 0.90f,
            spoolCy + spoolScale * 0.68f,
            glowPaint,
        )

        val wowFlutter = sin(effSec * 2.7f) * 0.22f + sin(effSec * 6.3f) * 0.045f
        val spoolSpinRad = effSec * 2.15f + wowFlutter
        spoolMaterial.rimIntensity = 0.46f + beat * 0.26f
        spoolMaterial.overallAlpha = 0.96f
        spoolMaterial.lightYawRad = 0.45f + sin(effSec * 0.85f) * 0.32f
        spoolMaterial.lightPitchRad = 0.68f
        meshRenderer.drawMesh(
            canvas = canvas,
            mesh = ScultaMeshAssets.analogTapeReel,
            cx = spoolCx,
            cy = spoolCy,
            scalePx = spoolScale,
            yawRad = sin(effSec * 0.60f) * 0.30f,
            pitchRad = -0.58f + beat * 0.05f,
            rollRad = spoolSpinRad,
            material = spoolMaterial,
            cameraZ = 4.2f,
            edgeStrokePx = 0.75f * u,
        )

        metaPaint.textSize = 9.5f * u
        metaPaint.color = alphaOf(0xFFFFB38A.toInt(), 0.62f + 0.20f * sin(effSec * 2.0f))
        canvas.drawText("15 IPS // TAPE ROLLING", vw * 0.5f, spoolCy + spoolScale * 1.12f, metaPaint)
        return true
    }

    override fun release() {
        nWords = 0
        if (wordsText.size > 24) {
            wordsText = Array(24) { "" }
            wordWidths = FloatArray(24)
            tapeCounters = Array(24) { "" }
        } else {
            wordsText.fill("")
            tapeCounters.fill("")
        }
        resetBaseState()
    }
}
