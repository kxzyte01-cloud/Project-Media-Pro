package com.projectmediapro.feature.captions

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Native 60 fps Android [Canvas] interpreter for user-importable `motion.json` 2D lyric packs.
 *
 * Covers line/word/character choreography, multi-line context, graphic primitives (scrim, pill,
 * grid, LED matrix, beat-reactive waveform, deterministic particles, camera stamp, divider,
 * redaction bar), optical FX passes (ghost trails, RGB split, radial bloom, vertical flare,
 * scanlines, procedural grain/grunge, bundled textures), and 9 reveal + 5 exit modes.
 *
 * Zero per-frame allocations inside [draw]; 100% scrub-deterministic from (positionMs, line,
 * beatGlow, playbackSpeed, pacingMode).
 */
class MotionLyricTemplate : BaseLyricTemplate() {

    private companion object {
        const val MAX_GHOSTS = 12
        const val MAX_ECHOES = 8
        const val MAX_LINES_HARD = 4
        const val MAX_JSON_READ_BYTES = 512 * 1024
        const val MAX_PRIMITIVES = 16
        const val MAX_TEXTURE_DIM_PX = 1080
        val WHITESPACE = Regex("\\s+")
        val COL_RED_SPLIT = Color.rgb(255, 68, 88)
        val COL_CYAN_SPLIT = Color.rgb(68, 224, 255)
    }

    // ---------- Loaded pack state (rebuilt only when pack path changes) ----------
    private var loadedPackPath: String? = null
    private var baseSpec: MotionLyricSpec = MotionLyricSpec()
    private var spec: MotionLyricSpec = MotionLyricSpec()
    private var appliedColorOverrides: MotionPackColorOverrides? = null
    private var appliedPhasePresetId: String? = null

    private var baseColUpcoming = 0xFF9FB3C8.toInt()
    private var baseColActive = 0xFFFFF6E5.toInt()
    private var baseColSpoken = 0xFFFFF6E5.toInt()
    private var baseColAccent = 0xFFFFB443.toInt()
    private var baseColSecondary = 0xFFE84838.toInt()
    private var baseColShadow = 0xFF050A14.toInt()
    private var baseColStroke = 0xFF050A14.toInt()
    private var baseColExitFrom = 0xFFFFB443.toInt()
    private var baseColExitTo = 0xFFE84838.toInt()
    private var baseGhostFrom = 0xFFFFB443.toInt()
    private var baseGhostTo = 0xFFE84838.toInt()

    private var colUpcoming = 0xFF9FB3C8.toInt()
    private var colActive = 0xFFFFF6E5.toInt()
    private var colSpoken = 0xFFFFF6E5.toInt()
    private var colAccent = 0xFFFFB443.toInt()
    private var colSecondary = 0xFFE84838.toInt()
    private var colShadow = 0xFF050A14.toInt()
    private var colStroke = 0xFF050A14.toInt()
    private var colExitFrom = 0xFFFFB443.toInt()
    private var colExitTo = 0xFFE84838.toInt()
    private val ghostColors = IntArray(MAX_GHOSTS)

    private var customTypeface: Typeface? = null
    private var baseSpecRegFace: Typeface = Typeface.SERIF
    private var baseSpecBoldFace: Typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    private var appliedFallbackFace: Typeface? = null
    private var cachedUnitMode = "WORD"
    private var cachedRevealMode = "FLASH_SNAP"
    private var cachedEasingMode = "CUBIC"
    private var cachedLoopMode = MotionLoopSpec.MODE_NONE
    private var cachedLoopScope = MotionLoopSpec.SCOPE_ACTIVE
    private var cachedExitMode = "CAMERA_PAN_LEFT"
    private var cachedPathMode = MotionLyricPathMath.MODE_NONE
    private var hasCurvePath = false
    private val scratchPathSample = MotionLyricPathMath.PathSample()
    private val scratchLoopSample = MotionLyricPhaseMath.PhaseSample()
    private val scratchExitSample = MotionLyricPhaseMath.ExitSample()
    private var primitiveCount = 0
    private var hasWordAccentPrimitives = false
    private val primitiveTypes = Array(MAX_PRIMITIVES) { "" }
    private val basePrimitivePrimaryColors = IntArray(MAX_PRIMITIVES)
    private val basePrimitiveSecondaryColors = IntArray(MAX_PRIMITIVES)
    private val primitivePrimaryColors = IntArray(MAX_PRIMITIVES)
    private val primitiveSecondaryColors = IntArray(MAX_PRIMITIVES)
    private var grainBitmap: Bitmap? = null
    private var textureBitmap: Bitmap? = null

    // ---------- Pre-allocated paints & scratch geometry ----------
    private val regPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val boldPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val stampPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.MONOSPACE
        letterSpacing = 0.14f
    }
    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bloomRadialPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flareStreakPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scrimPaint = Paint()
    private val grainPaint = Paint()
    private val texturePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fm = Paint.FontMetrics()
    private val scratchRect = RectF()
    private val charBuf = CharArray(1)

    // ---------- Cached per-line layout arrays ----------
    private var words: List<CaptionWord> = emptyList()
    private var wordCount = 0
    private var builtFor: CaptionLine? = null
    private var layoutDirty = true

    private var cap = 0
    private var boldW = FloatArray(0)
    private var regW = FloatArray(0)
    private var wx = FloatArray(0)
    private var wy = FloatArray(0)
    private var wSmear = FloatArray(0)
    private var wSeed = LongArray(0)
    private var xRel = FloatArray(0)
    private var lineW = FloatArray(MAX_LINES_HARD + 2)
    private var lineStartX = FloatArray(MAX_LINES_HARD + 2)
    private var lineOf = IntArray(0)

    private var linesUsed = 1
    private var spaceW = 0f
    private var fSize = 0f
    private var lineH = 0f
    private var blockLeft = 0f
    private var blockTop = 0f
    private var blockBottom = 0f
    private var maxLineW = 0f
    private var scrimTop = 0f
    private var scrimH = 1f

    override fun onSize(w: Int, h: Int) {
        super.onSize(w, h)
        layoutDirty = true
    }

    fun loadPackIfNeeded(packJsonPath: String?): Boolean {
        if (packJsonPath.isNullOrBlank()) return false
        if (packJsonPath == loadedPackPath) return true
        val file = File(packJsonPath)
        if (!file.isFile || file.length() <= 0L || file.length() > MAX_JSON_READ_BYTES) {
            return false
        }
        val parsed = runCatching {
            MotionLyricSpecCodec.parse(file.readText(Charsets.UTF_8))
        }.getOrNull() ?: return false

        applySpec(parsed, file.parentFile)
        loadedPackPath = packJsonPath
        layoutDirty = true
        return true
    }

    fun applyInlineSpec(newSpec: MotionLyricSpec, packDir: File? = null) {
        applySpec(newSpec, packDir)
        loadedPackPath = newSpec.id
        layoutDirty = true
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
        previousLines: List<CaptionLine> = emptyList(),
        fallbackTypeface: Typeface? = null,
        colorOverrides: MotionPackColorOverrides? = null,
        phasePresetId: String? = null,
    ): Boolean {
        if (widthPx <= 0 || heightPx <= 0) return false
        ensureViewport(widthPx, heightPx)
        applyRuntimeOverrides(colorOverrides, phasePresetId)

        if (line == null) {
            lineChanged(null)
            builtFor = null
            words = emptyList()
            wordCount = 0
            return false
        }
        if (positionMs < line.startMs) return false

        if (customTypeface == null && fallbackTypeface !== appliedFallbackFace) {
            appliedFallbackFace = fallbackTypeface
            if (fallbackTypeface != null) {
                regPaint.typeface = fallbackTypeface
                boldPaint.typeface = Typeface.create(fallbackTypeface, Typeface.BOLD)
            } else {
                regPaint.typeface = baseSpecRegFace
                boldPaint.typeface = baseSpecBoldFace
            }
            ghostPaint.typeface = boldPaint.typeface
            layoutDirty = true
        }

        val changed = lineChanged(line)
        if (changed || builtFor !== line) {
            rebuildLine(line)
            builtFor = line
        }
        if (layoutDirty) {
            rebuildLayout()
            layoutDirty = false
        }
        if (wordCount == 0 || fSize <= 0f) return false

        val spd = SyncMath.speed(playbackSpeed)
        val fade = SyncMath.clamp01(SyncMath.exitFade(positionMs, line, pacingMode, spd))
        if (fade <= 0.001f) return false
        val beat = SyncMath.clamp01(beatGlow)
        val effSec = SyncMath.effSec(positionMs, spd)

        // 1. Optional bundled texture & back graphic primitives.
        drawBundledTexture(canvas, fade)
        drawPrimitives(canvas, "BACK", positionMs, fade, beat, effSec, line)

        // 2. Optional multi-line scrolling context above the active block.
        val ctxCount = spec.contextLinesBefore.coerceIn(0, 3)
        if (ctxCount > 0 && previousLines.isNotEmpty()) {
            drawContextLines(canvas, previousLines, line, ctxCount, fade)
        }

        // 3. Exit transform & camera-pan echoes.
        val pe = 1f - fade
        val panEase = SyncMath.easeInOutCubic(pe)
        val exitShiftX: Float
        val exitShiftY: Float
        if (pe > 0.001f && !MotionLyricPhaseMath.isPerWordExitMode(cachedExitMode)) {
            MotionLyricPhaseMath.sampleExit(
                normalizedMode = cachedExitMode,
                exitProgress = pe,
                wordIndex = 0,
                wordSeed = 0L,
                viewportW = vw.toFloat(),
                viewportH = vh.toFloat(),
                panDistanceFraction = spec.exit.panDistanceFraction,
                out = scratchExitSample,
            )
            exitShiftX = scratchExitSample.dxPx
            exitShiftY = scratchExitSample.dyPx
        } else {
            exitShiftX = 0f
            exitShiftY = 0f
        }

        val echoCount = spec.exit.echoCount.coerceIn(0, MAX_ECHOES)
        val echoGate = SyncMath.clamp01(pe * 6f)
        if (echoCount > 0 && echoGate > 0.01f && (abs(exitShiftX) > 0.5f || abs(exitShiftY) > 0.5f)) {
            val stepDir = if (exitShiftX < 0f) 1f else -1f
            val echoStep = panEase * vw * 0.048f * stepDir
            var k = echoCount
            while (k >= 1) {
                val kf = k / echoCount.toFloat()
                val ea = fade * spec.exit.echoAlpha.coerceIn(0f, 1f) * (1f - 0.62f * kf) * echoGate
                drawExitEcho(canvas, positionMs, exitShiftX + k * echoStep, exitShiftY, lerpColor(colExitFrom, colExitTo, kf), ea)
                k--
            }
        }

        // 4. Optional wipe-out clip on exit.
        val wipeClip = cachedExitMode == "WIPE_OUT" && pe > 0.005f
        if (wipeClip) {
            canvas.save()
            canvas.clipRect(0f, 0f, vw * fade, vh.toFloat())
        }

        // 5. Main text pass (LINE / WORD / CHAR granularity).
        drawMainUnits(canvas, positionMs, exitShiftX, exitShiftY, fade, beat, effSec, line, pacingMode, spd)

        if (wipeClip) {
            canvas.restore()
        }

        // 6. Front primitives & post-FX overlays (scanlines, grain).
        drawPrimitives(canvas, "FRONT", positionMs, fade, beat, effSec, line)
        drawPostFx(canvas, fade, effSec)
        return true
    }

    override fun release() {
        words = emptyList()
        wordCount = 0
        builtFor = null
        loadedPackPath = null
        appliedColorOverrides = null
        appliedPhasePresetId = null
        cachedLoopMode = MotionLoopSpec.MODE_NONE
        cachedLoopScope = MotionLoopSpec.SCOPE_ACTIVE
        customTypeface = null
        appliedFallbackFace = null
        primitiveCount = 0
        hasWordAccentPrimitives = false
        layoutDirty = true
        fSize = 0f
        grainBitmap?.let { if (!it.isRecycled) it.recycle() }
        grainBitmap = null
        textureBitmap?.let { if (!it.isRecycled) it.recycle() }
        textureBitmap = null
        grainPaint.shader = null
        resetBaseState()
    }

    // =========================================================================
    // Spec Application (runs only when pack changes)
    // =========================================================================

    private fun applySpec(newSpec: MotionLyricSpec, packDir: File?) {
        baseSpec = newSpec
        spec = newSpec
        appliedColorOverrides = null
        appliedPhasePresetId = null

        baseColUpcoming = MotionLyricSpecCodec.parseColor(newSpec.palette.upcomingHex, 0xFF9FB3C8.toInt())
        baseColActive = MotionLyricSpecCodec.parseColor(newSpec.palette.activeHex, 0xFFFFF6E5.toInt())
        baseColSpoken = MotionLyricSpecCodec.parseColor(newSpec.palette.spokenHex, baseColActive)
        baseColAccent = MotionLyricSpecCodec.parseColor(newSpec.palette.accentHex, 0xFFFFB443.toInt())
        baseColSecondary = MotionLyricSpecCodec.parseColor(newSpec.palette.secondaryAccentHex, 0xFFE84838.toInt())
        baseColShadow = MotionLyricSpecCodec.parseColor(newSpec.palette.shadowHex, 0xFF050A14.toInt())
        baseColStroke = MotionLyricSpecCodec.parseColor(newSpec.fx.strokeColorHex, baseColShadow)
        baseColExitFrom = MotionLyricSpecCodec.parseColor(newSpec.exit.echoColorFromHex, baseColAccent)
        baseColExitTo = MotionLyricSpecCodec.parseColor(newSpec.exit.echoColorToHex, baseColSecondary)
        baseGhostFrom = MotionLyricSpecCodec.parseColor(newSpec.fx.ghostColorFromHex, baseColAccent)
        baseGhostTo = MotionLyricSpecCodec.parseColor(newSpec.fx.ghostColorToHex, baseColSecondary)

        // Resolve typeface (bundled font inside pack dir takes priority).
        customTypeface = resolvePackFont(packDir, newSpec.bundledFont)
        val baseFace = customTypeface ?: when (newSpec.fontFamily.uppercase(Locale.ROOT)) {
            "SANS" -> Typeface.SANS_SERIF
            "MONO" -> Typeface.MONOSPACE
            "CONDENSED" -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
            else -> Typeface.SERIF
        }
        baseSpecRegFace = baseFace
        baseSpecBoldFace = Typeface.create(baseFace, Typeface.BOLD)
        appliedFallbackFace = null
        regPaint.typeface = baseSpecRegFace
        boldPaint.typeface = baseSpecBoldFace
        ghostPaint.typeface = baseSpecBoldFace

        val prims = newSpec.primitives
        primitiveCount = min(prims.size, MAX_PRIMITIVES)
        cachedUnitMode = newSpec.unit.uppercase(Locale.ROOT)
        refreshPhaseModeCaches(newSpec)
        cachedPathMode = newSpec.path.mode.uppercase(Locale.ROOT)
        hasCurvePath = MotionLyricPathMath.isActiveMode(cachedPathMode) && newSpec.path.curvature > 0.001f

        var anyWordAccent = false
        for (pIdx in 0 until primitiveCount) {
            val p = prims[pIdx]
            val normType = p.type.uppercase(Locale.ROOT)
            primitiveTypes[pIdx] = normType
            basePrimitivePrimaryColors[pIdx] = MotionLyricSpecCodec.parseColor(p.colorHex, baseColShadow)
            basePrimitiveSecondaryColors[pIdx] = MotionLyricSpecCodec.parseColor(p.secondaryColorHex, baseColAccent)
            if (normType == "WORD_BURST" || normType == "WORD_RIPPLE" || normType == "ACTIVE_WORD_PILL") {
                anyWordAccent = true
            }
        }
        hasWordAccentPrimitives = anyWordAccent
        val ls = newSpec.letterSpacingEm.coerceIn(-0.05f, 0.35f)
        regPaint.letterSpacing = ls
        boldPaint.letterSpacing = ls
        ghostPaint.letterSpacing = ls
        strokePaint.letterSpacing = ls

        rebuildResolvedColors(null)

        // Optional pre-baked procedural grain tile.
        grainBitmap?.let { if (!it.isRecycled) it.recycle() }
        grainBitmap = null
        grainPaint.shader = null
        if (newSpec.fx.grainAlpha > 0.005f) {
            val tile = Textures.grainTile(64, newSpec.id.hashCode().toLong(), newSpec.fx.grainWarm)
            grainBitmap = tile
            grainPaint.shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }

        // Optional bundled overlay texture inside pack dir.
        textureBitmap?.let { if (!it.isRecycled) it.recycle() }
        textureBitmap = resolvePackTexture(packDir, newSpec.fx.bundledTexture)
    }

    private fun effectiveStrokeWidthPx(): Float {
        val baseU = spec.fx.strokeWidthU.coerceIn(0f, 8f)
        val effU = if (baseU <= 0.01f && appliedColorOverrides?.strokeColorArgb != null) 1.6f else baseU
        return effU * u
    }

    private fun refreshPhaseModeCaches(activeSpec: MotionLyricSpec) {
        cachedRevealMode = activeSpec.reveal.mode.uppercase(Locale.ROOT)
        cachedEasingMode = activeSpec.reveal.easing.uppercase(Locale.ROOT)
        cachedLoopMode = activeSpec.loop.mode.uppercase(Locale.ROOT)
        cachedLoopScope = activeSpec.loop.scope.uppercase(Locale.ROOT)
        cachedExitMode = activeSpec.exit.mode.uppercase(Locale.ROOT)
    }

    private fun applyRuntimeOverrides(
        colorOverrides: MotionPackColorOverrides?,
        phasePresetId: String?,
    ) {
        if (phasePresetId != appliedPhasePresetId) {
            appliedPhasePresetId = phasePresetId
            spec = MotionLyricPhasePresets.applyPresetToSpec(baseSpec, phasePresetId)
            refreshPhaseModeCaches(spec)
        }
        val normalizedColors = colorOverrides?.takeIf { it.hasAnyOverride }
        if (normalizedColors != appliedColorOverrides) {
            appliedColorOverrides = normalizedColors
            rebuildResolvedColors(normalizedColors)
        }
    }

    private fun rebuildResolvedColors(overrides: MotionPackColorOverrides?) {
        colActive = overrides?.activeColorArgb?.toInt() ?: baseColActive
        colSpoken = overrides?.spokenColorArgb?.toInt()
            ?: if (overrides?.activeColorArgb != null && baseColSpoken == baseColActive) colActive else baseColSpoken
        colUpcoming = overrides?.upcomingColorArgb?.toInt() ?: baseColUpcoming
        colAccent = overrides?.accentColorArgb?.toInt() ?: baseColAccent
        colSecondary = overrides?.secondaryAccentColorArgb?.toInt() ?: baseColSecondary
        colShadow = overrides?.shadowColorArgb?.toInt() ?: baseColShadow
        colStroke = overrides?.strokeColorArgb?.toInt() ?: baseColStroke

        colExitFrom = if (overrides?.accentColorArgb != null) colAccent else baseColExitFrom
        colExitTo = when {
            overrides?.secondaryAccentColorArgb != null -> colSecondary
            overrides?.accentColorArgb != null && baseColExitTo == baseColAccent -> colAccent
            else -> baseColExitTo
        }

        val gFrom = if (overrides?.accentColorArgb != null) colAccent else baseGhostFrom
        val gTo = when {
            overrides?.secondaryAccentColorArgb != null -> colSecondary
            overrides?.accentColorArgb != null && baseGhostTo == baseColAccent -> colAccent
            else -> baseGhostTo
        }
        val gCount = spec.fx.ghostCount.coerceIn(1, MAX_GHOSTS)
        val denom = max(1, gCount - 1).toFloat()
        for (k in 0 until MAX_GHOSTS) {
            ghostColors[k] = lerpColor(gFrom, gTo, min(1f, k / denom) * 0.92f)
        }

        for (pIdx in 0 until primitiveCount) {
            val basePri = basePrimitivePrimaryColors[pIdx]
            val baseSec = basePrimitiveSecondaryColors[pIdx]
            primitivePrimaryColors[pIdx] = when {
                overrides?.accentColorArgb != null && basePri == baseColAccent -> colAccent
                overrides?.shadowColorArgb != null && basePri == baseColShadow -> colShadow
                overrides?.activeColorArgb != null && basePri == baseColActive -> colActive
                else -> basePri
            }
            primitiveSecondaryColors[pIdx] = when {
                overrides?.accentColorArgb != null && baseSec == baseColAccent -> colAccent
                overrides?.secondaryAccentColorArgb != null && baseSec == baseColSecondary -> colSecondary
                else -> baseSec
            }
        }

        // Rebuild unit-space optical shaders from resolved palette (runs only on pack load or color change).
        bloomRadialPaint.shader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(alphaOf(colActive, 0.72f), alphaOf(colAccent, 0.30f), alphaOf(colAccent, 0f)),
            floatArrayOf(0f, 0.38f, 1f),
            Shader.TileMode.CLAMP,
        )
        flareStreakPaint.shader = LinearGradient(
            0f, -1f, 0f, 1f,
            intArrayOf(alphaOf(colAccent, 0f), alphaOf(colActive, 0.80f), alphaOf(colAccent, 0f)),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        scrimPaint.shader = LinearGradient(
            0f, 0f, 0f, 1f,
            intArrayOf(alphaOf(colShadow, 0f), alphaOf(colShadow, 0.30f), alphaOf(colShadow, 0f)),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    private fun resolvePackFont(packDir: File?, relPath: String?): Typeface? {
        if (packDir == null || relPath.isNullOrBlank()) return null
        val candidate = safeResolveInside(packDir, relPath) ?: return null
        return runCatching { Typeface.createFromFile(candidate) }.getOrNull()
    }

    private fun resolvePackTexture(packDir: File?, relPath: String?): Bitmap? {
        if (packDir == null || relPath.isNullOrBlank()) return null
        val candidate = safeResolveInside(packDir, relPath) ?: return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(candidate.absolutePath, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return@runCatching null
            var sample = 1
            var longest = max(w, h)
            while (longest / sample > MAX_TEXTURE_DIM_PX) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(candidate.absolutePath, decodeOpts)
        }.getOrNull()
    }

    private fun safeResolveInside(packDir: File, relPath: String): File? {
        val clean = relPath.trim().replace('\\', '/')
        if (clean.isEmpty() || clean.startsWith("/") || clean.contains("..")) return null
        return runCatching {
            val root = packDir.canonicalPath.let { if (it.endsWith(File.separator)) it else "$it${File.separator}" }
            val file = File(packDir, clean)
            if (file.canonicalPath.startsWith(root) && file.isFile) file else null
        }.getOrNull()
    }

    // =========================================================================
    // Drawing Passes (zero allocations)
    // =========================================================================

    private fun drawMainUnits(
        canvas: Canvas,
        pos: Long,
        shiftX: Float,
        shiftY: Float,
        fade: Float,
        beat: Float,
        effSec: Float,
        line: CaptionLine,
        mode: LyricsPacingMode,
        spd: Float,
    ) {
        val bloomMul = mode.bloomMul
        val revealMode = cachedRevealMode
        val unitMode = cachedUnitMode
        val lp = SyncMath.lineProgress(pos, line)
        val ghostCount = spec.fx.ghostCount.coerceIn(0, MAX_GHOSTS)
        val rgbSplit = spec.fx.rgbSplitU * u * (1f + beat * spec.fx.rgbBeatScale)
        val stepFps = spec.fx.stepFps.coerceIn(0f, 30f)
        val steppedPos = if (stepFps >= 1f) {
            val stepMs = max(1L, (1000f / stepFps).toLong())
            (pos / stepMs) * stepMs
        } else {
            pos
        }
        val boilU = spec.fx.boilU.coerceIn(0f, 6f)
        val boilTick = if (boilU > 0.01f) {
            val boilFps = if (stepFps >= 1f) stepFps else 12f
            floor(effSec * boilFps).toLong()
        } else {
            0L
        }

        val isSpotlightSweep = revealMode == "SPOTLIGHT_SWEEP"
        val spotHalfW = max(fSize * 1.4f, maxLineW * spec.fx.spotlightWidthFraction.coerceIn(0.10f, 0.70f))
        val spotCenterX = if (isSpotlightSweep) {
            blockLeft - spotHalfW * 0.5f + (maxLineW + spotHalfW) * SyncMath.easeInOutCubic(lp)
        } else {
            0f
        }
        if (isSpotlightSweep && maxLineW > 1f) {
            val spotCy = (blockTop + blockBottom) * 0.5f
            val beamA = (0.28f + 0.14f * beat) * fade
            if (beamA > 0.01f) {
                bloomRadialPaint.alpha = (SyncMath.clamp01(beamA) * 255f).toInt()
                canvas.save()
                canvas.translate(spotCenterX + shiftX, spotCy + shiftY)
                canvas.scale(spotHalfW * 1.15f, max(fSize * 1.5f, (blockBottom - blockTop) * 0.95f))
                canvas.drawCircle(0f, 0f, 1f, bloomRadialPaint)
                canvas.restore()
            }
        }

        // Hoisted onset flash-cut pass: draw at most ONCE behind all words (never veiling prior words).
        val flashCut = spec.fx.flashCutAlpha.coerceIn(0f, 0.85f)
        if (flashCut > 0.005f) {
            var maxFcT = 0f
            if (unitMode == "LINE") {
                val lineEntry = max(80f, SyncMath.entryMs(max(120L, line.endMs - line.startMs).toFloat(), mode, spd) * 1.4f)
                val lineEp = SyncMath.clamp01((max(line.startMs, steppedPos) - line.startMs).toFloat() / lineEntry)
                if (lineEp < 0.18f) maxFcT = 1f - SyncMath.clamp01(lineEp / 0.18f)
            } else {
                for (j in 0 until wordCount) {
                    val wj = words[j]
                    if (pos < wj.startMs || SyncMath.wordProgress(pos, wj) >= 1f) continue
                    val wEntry = max(55f, SyncMath.entryMs(SyncMath.wordDur(wj), mode, spd))
                    val wEp = SyncMath.clamp01((max(wj.startMs, steppedPos) - wj.startMs).toFloat() / wEntry)
                    if (wEp < 0.18f) {
                        val tVal = 1f - SyncMath.clamp01(wEp / 0.18f)
                        if (tVal > maxFcT) maxFcT = tVal
                    }
                }
            }
            if (maxFcT > 0.01f) {
                val fcA = flashCut * maxFcT * maxFcT * (0.75f + 0.25f * beat) * fade
                if (fcA > 0.005f) {
                    shapePaint.color = alphaOf(colActive, fcA)
                    canvas.drawRect(0f, scrimTop, vw.toFloat(), scrimTop + scrimH, shapePaint)
                }
            }
        }

        for (i in 0 until wordCount) {
            val w = words[i]
            val boilDx: Float
            val boilDy: Float
            val boilTilt: Float
            if (boilU > 0.01f) {
                val bSeed = wSeed[i] + boilTick * 7919L
                boilDx = (HashRand.f01(bSeed) - 0.5f) * 2f * boilU * u
                boilDy = (HashRand.f01(bSeed + 13L) - 0.5f) * 2f * boilU * u
                boilTilt = if (boilU >= 0.8f) (HashRand.f01(bSeed + 29L) - 0.5f) * 0.9f else 0f
            } else {
                boilDx = 0f
                boilDy = 0f
                boilTilt = 0f
            }
            val rowIdx = lineOf[i].coerceIn(0, lineW.lastIndex)
            val rowW = max(1f, lineW[rowIdx])
            val rowX0 = lineStartX[rowIdx]
            val perCharCurve = hasCurvePath && (unitMode == "CHAR" || revealMode == "TYPEWRITER")
            var pathDx = 0f
            var pathDy = 0f
            var pathTilt = 0f
            if (hasCurvePath && !perCharCurve) {
                val uNorm = ((wx[i] + boldW[i] * 0.5f - rowX0) / rowW).coerceIn(0f, 1f)
                MotionLyricPathMath.sample(
                    normalizedMode = cachedPathMode,
                    uNorm = uNorm,
                    lineWidthPx = rowW,
                    curvature = spec.path.curvature,
                    waveCycles = spec.path.waveCycles,
                    phaseSpeed = spec.path.phaseSpeed,
                    effSec = effSec,
                    followTangent = spec.path.followTangent,
                    out = scratchPathSample,
                )
                pathDx = scratchPathSample.xOffset
                pathDy = scratchPathSample.yOffset
                pathTilt = scratchPathSample.tangentDeg
            }
            val bx = wx[i] + shiftX + boilDx + pathDx
            val by = wy[i] + shiftY + boilDy + pathDy

            val isUpcoming = if (unitMode == "LINE" || isSpotlightSweep) false else pos < w.startMs
            if (isUpcoming) {
                val upAlpha = spec.palette.upcomingAlpha.coerceIn(0f, 1f) * fade
                if (upAlpha > 0.004f) {
                    regPaint.color = alphaOf(colUpcoming, upAlpha)
                    val cx = if (spec.boldActive) bx + (boldW[i] - regW[i]) * 0.5f else bx
                    if (perCharCurve && rowW > 1f) {
                        val rowOrigin = rowX0 + shiftX + boilDx
                        var ux = cx
                        for (cIdx in 0 until w.text.length) {
                            charBuf[0] = w.text[cIdx]
                            val cw = regPaint.measureText(charBuf, 0, 1)
                            val uChar = ((ux + cw * 0.5f - rowOrigin) / rowW).coerceIn(0f, 1f)
                            MotionLyricPathMath.sample(
                                normalizedMode = cachedPathMode,
                                uNorm = uChar,
                                lineWidthPx = rowW,
                                curvature = spec.path.curvature,
                                waveCycles = spec.path.waveCycles,
                                phaseSpeed = spec.path.phaseSpeed,
                                effSec = effSec,
                                followTangent = spec.path.followTangent,
                                out = scratchPathSample,
                            )
                            val dxC = ux + scratchPathSample.xOffset
                            val dyC = by + scratchPathSample.yOffset
                            val tiltC = scratchPathSample.tangentDeg
                            if (abs(tiltC) > 0.05f) {
                                canvas.save()
                                canvas.rotate(tiltC, dxC + cw * 0.5f, dyC + (fm.ascent + fm.descent) * 0.5f)
                                canvas.drawText(charBuf, 0, 1, dxC, dyC, regPaint)
                                canvas.restore()
                            } else {
                                canvas.drawText(charBuf, 0, 1, dxC, dyC, regPaint)
                            }
                            ux += cw
                        }
                    } else if (abs(pathTilt) > 0.05f) {
                        canvas.save()
                        canvas.rotate(pathTilt, cx + regW[i] * 0.5f, by + (fm.ascent + fm.descent) * 0.5f)
                        canvas.drawText(w.text, cx, by, regPaint)
                        canvas.restore()
                    } else {
                        canvas.drawText(w.text, cx, by, regPaint)
                    }
                }
                continue
            }

            val started = (unitMode == "LINE") || (pos >= w.startMs)
            val evalPos = max(w.startMs, steppedPos)
            val wp = if (unitMode == "LINE") lp else if (started) SyncMath.wordProgress(evalPos, w) else 0f
            val active = if (unitMode == "LINE") true else (started && SyncMath.wordProgress(pos, w) < 1f)
            val wordDur = SyncMath.wordDur(w)
            val entry = max(55f, SyncMath.entryMs(wordDur, mode, spd))
            val ep = if (!started) {
                0f
            } else if (unitMode == "LINE") {
                SyncMath.clamp01((max(line.startMs, steppedPos) - line.startMs).toFloat() / max(80f, entry * 1.4f))
            } else {
                SyncMath.clamp01((evalPos - w.startMs).toFloat() / entry)
            }
            val eased = applyEasing(ep, cachedEasingMode, mode.overshoot)
            val flashStart = spec.reveal.flashStart.coerceIn(0.01f, 0.85f)
            val flashEnd = max(flashStart + 0.04f, spec.reveal.flashEnd.coerceIn(0.05f, 0.99f))
            val snap = if (revealMode == "FLASH_SNAP") {
                SyncMath.smoothstep(SyncMath.clamp01((ep - flashStart) / (flashEnd - flashStart)))
            } else {
                eased
            }
            val flashPeak = if (started) {
                SyncMath.clamp01(1f - abs(ep - (flashStart + flashEnd) * 0.5f) / 0.09f)
            } else {
                0f
            }

            val spotLit = if (isSpotlightSweep) {
                val dist = abs((bx + boldW[i] * 0.5f) - (spotCenterX + shiftX)) / max(1f, spotHalfW)
                SyncMath.smoothstep(SyncMath.clamp01(1f - dist))
            } else {
                0f
            }

            // Active word radial bloom, vertical flare, and active-word accents (burst/ripple/karaoke pill).
            val bloomActive = if (isSpotlightSweep) spotLit > 0.05f else active
            if (bloomActive && (spec.fx.radialBloomAlpha > 0.005f || spec.fx.linearFlareAlpha > 0.005f)) {
                val bloomFade = if (isSpotlightSweep) fade * spotLit else fade
                drawActiveBloom(canvas, bx, by, boldW[i], beat, bloomMul, flashPeak, bloomFade)
            }
            if (active && started && hasWordAccentPrimitives) {
                drawWordAccents(canvas, bx, by, boldW[i], ep, beat, fade, wSeed[i])
            }

            // Shutter-drag / motion-echo ghosts.
            if (started && ghostCount > 0 && ep < 1f) {
                drawGhostTrail(canvas, w.text, bx, by, boldW[i], ep, wSmear[i], wSeed[i], ghostCount, beat, fade)
            }

            // Latent upcoming word fades out during FLASH_SNAP.
            if (revealMode == "FLASH_SNAP" && snap < 1f) {
                regPaint.color = alphaOf(colUpcoming, spec.palette.upcomingAlpha * (1f - snap) * fade)
                val cx = if (spec.boldActive) bx + (boldW[i] - regW[i]) * 0.5f else bx
                if (abs(pathTilt) > 0.05f) {
                    canvas.save()
                    canvas.rotate(pathTilt, cx + regW[i] * 0.5f, by + (fm.ascent + fm.descent) * 0.5f)
                    canvas.drawText(w.text, cx, by, regPaint)
                    canvas.restore()
                } else {
                    canvas.drawText(w.text, cx, by, regPaint)
                }
            }

            // 3-Phase Loop (smoothly ramps in as In phase settles, attenuates with Out fade).
            val loopEligible = cachedLoopMode != MotionLoopSpec.MODE_NONE &&
                started &&
                (cachedLoopScope == MotionLoopSpec.SCOPE_ALL || active)
            if (loopEligible) {
                val loopWeight = SyncMath.smoothstep(SyncMath.clamp01((ep - 0.35f) / 0.65f)) * fade
                MotionLyricPhaseMath.sampleLoop(
                    normalizedMode = cachedLoopMode,
                    effSec = effSec,
                    wordIndex = i,
                    wordSeed = wSeed[i],
                    speedHz = spec.loop.speedHz,
                    intensity = spec.loop.intensity,
                    beat = beat,
                    beatBoost = spec.loop.beatBoost,
                    weight = loopWeight,
                    out = scratchLoopSample,
                )
            } else {
                scratchLoopSample.reset()
            }

            // 3-Phase Per-Word Exit (ZOOM_OUT, ZOOM_BURST, SCATTER_UP).
            val exitPe = 1f - fade
            if (exitPe > 0.001f && MotionLyricPhaseMath.isPerWordExitMode(cachedExitMode)) {
                MotionLyricPhaseMath.sampleExit(
                    normalizedMode = cachedExitMode,
                    exitProgress = exitPe,
                    wordIndex = i,
                    wordSeed = wSeed[i],
                    viewportW = vw.toFloat(),
                    viewportH = vh.toFloat(),
                    panDistanceFraction = spec.exit.panDistanceFraction,
                    out = scratchExitSample,
                )
            } else {
                scratchExitSample.reset()
            }

            // Compute unit transform from In (reveal) + Loop + Out (exit) phases.
            var dx = spec.reveal.slideXU * u * (1f - eased) + scratchLoopSample.dxU * u + scratchExitSample.dxPx
            var dy = spec.reveal.slideYU * u * (1f - eased) + scratchLoopSample.dyU * u + scratchExitSample.dyPx
            if (revealMode == "SLIDE_UP") dy += fSize * 0.45f * (1f - eased)
            if (spec.reveal.waveAmpU > 0.01f) {
                dy += sin(effSec * spec.reveal.waveFreq + i * 0.85f) * spec.reveal.waveAmpU * u
            }
            var scaleX = 1f
            var scaleY = 1f
            val pop = if (started && ep < 1f) spec.reveal.popScale.coerceIn(0f, 0.6f) * flashPeak else 0f
            val beatBump = if (active && started) spec.reveal.beatScale.coerceIn(0f, 0.35f) * beat else 0f
            val totalScale = 1f + pop + beatBump
            scaleX *= totalScale * scratchLoopSample.scaleX * scratchExitSample.scaleX
            scaleY *= totalScale * scratchLoopSample.scaleY * scratchExitSample.scaleY
            if (revealMode == "SPLIT_FLAP") {
                scaleY *= max(0.08f, SyncMath.easeOutCubic(ep))
            } else if (revealMode == "SQUASH_STRETCH" && ep < 1f) {
                val sq = exp(-ep * 5.2f) * sin(ep * 11.5f) * 0.24f
                val sxMul = max(0.72f, 1f + sq)
                scaleX *= sxMul
                scaleY *= (1f / sxMul)
            }
            val clampedEased = SyncMath.clamp01(eased)
            val tilt = spec.reveal.tiltDeg * (if (i % 2 == 0) 1f else -1f) * (1f - 0.5f * clampedEased) +
                boilTilt + pathTilt + scratchLoopSample.rotationDeg + scratchExitSample.rotationDeg

            val useBold = if (active) spec.boldActive else spec.boldSpoken
            val paint = if (useBold) boldPaint else regPaint
            val width = if (useBold) boldW[i] else regW[i]
            val baseColor = when {
                isSpotlightSweep -> lerpColor(colUpcoming, colActive, spotLit)
                active -> colActive
                else -> colSpoken
            }
            val lift = SyncMath.clamp01(
                (if (isSpotlightSweep) beat * spec.palette.beatLift * bloomMul * spotLit else if (active) beat * spec.palette.beatLift * bloomMul else 0f) +
                    flashPeak * 0.22f +
                    spotLit * 0.30f +
                    scratchLoopSample.glowLift,
            )
            val frontColor = lerpColor(baseColor, Color.WHITE, lift)
            val rawWordAlpha = if (isSpotlightSweep) {
                fade * (spec.palette.upcomingAlpha.coerceIn(0.12f, 1f) + (1f - spec.palette.upcomingAlpha.coerceIn(0.12f, 1f)) * spotLit)
            } else {
                fade * (if (revealMode == "FLASH_SNAP") snap else clampedEased) * (if (active) 1f else spec.palette.spokenAlpha)
            }
            val wordAlpha = SyncMath.clamp01(rawWordAlpha * scratchLoopSample.alphaMul * scratchExitSample.alphaMul)
            if (wordAlpha <= 0.004f) continue

            // Per-character or reveal-clipped drawing.
            when {
                unitMode == "CHAR" || revealMode == "TYPEWRITER" -> {
                    drawByChar(canvas, w.text, bx + dx, by + dy, wp, ep, revealMode, rgbSplit, paint, frontColor, wordAlpha, effSec, i, rowX0 + shiftX + boilDx, rowW)
                }
                revealMode == "KARAOKE_WIPE" -> {
                    // Draw upcoming base, then clip active wipe over it.
                    regPaint.color = alphaOf(colUpcoming, spec.palette.upcomingAlpha * fade)
                    canvas.drawText(w.text, bx + dx, by + dy, regPaint)
                    canvas.save()
                    canvas.clipRect(bx + dx, by + dy + fm.ascent - 4f * u, bx + dx + width * wp, by + dy + fm.descent + 4f * u)
                    drawStyledWord(canvas, w.text, bx + dx, by + dy, width, scaleX, scaleY, tilt, rgbSplit, paint, frontColor, fade)
                    canvas.restore()
                }
                revealMode == "MATTE_WINDOW" -> {
                    val padStroke = effectiveStrokeWidthPx()
                    if (ep >= 1f && clampedEased >= 0.999f) {
                        drawStyledWord(canvas, w.text, bx + dx, by, width, scaleX, scaleY, 0f, rgbSplit, paint, frontColor, fade)
                    } else {
                        canvas.save()
                        canvas.clipRect(bx - 2f * u - padStroke, by + fm.ascent - 2f * u - padStroke, bx + width + 2f * u + padStroke, by + fm.descent + 2f * u + padStroke)
                        drawStyledWord(canvas, w.text, bx + dx, by + fSize * 0.9f * (1f - eased), width, scaleX, scaleY, 0f, rgbSplit, paint, frontColor, fade)
                        canvas.restore()
                    }
                }
                revealMode == "SLOT_ROLL" -> {
                    val padStroke = effectiveStrokeWidthPx()
                    if (ep >= 1f && clampedEased >= 0.999f) {
                        drawStyledWord(canvas, w.text, bx + dx, by, width, scaleX, scaleY, 0f, rgbSplit, paint, frontColor, wordAlpha)
                    } else {
                        val slotTop = by + fm.ascent - 2f * u - padStroke
                        val slotBottom = by + fm.descent + 2f * u + padStroke
                        val slotH = max(fSize, slotBottom - slotTop)
                        canvas.save()
                        canvas.clipRect(bx - 4f * u - padStroke, slotTop, bx + width + 4f * u + padStroke, slotBottom)
                        val rollY = slotH * (1f - clampedEased)
                        if (ep < 0.85f) {
                            drawStyledWord(
                                canvas, w.text, bx + dx, by + rollY - slotH, width,
                                scaleX, scaleY, 0f, rgbSplit, paint, colUpcoming, wordAlpha * (1f - clampedEased) * 0.65f,
                            )
                        }
                        drawStyledWord(canvas, w.text, bx + dx, by + rollY, width, scaleX, scaleY, 0f, rgbSplit, paint, frontColor, wordAlpha)
                        canvas.restore()
                    }
                }
                revealMode == "REDACT_SLIDE" -> {
                    drawStyledWord(canvas, w.text, bx + dx, by + dy, width, scaleX, scaleY, tilt, rgbSplit, paint, frontColor, wordAlpha)
                    if (ep < 0.92f) {
                        val barLeft = bx + width * clampedEased
                        shapePaint.color = alphaOf(colAccent, fade * (1f - clampedEased * 0.5f))
                        scratchRect.set(barLeft, by + fm.ascent, max(barLeft, bx + width + 2f * u), by + fm.descent)
                        canvas.drawRect(scratchRect, shapePaint)
                    }
                }
                else -> {
                    drawStyledWord(canvas, w.text, bx + dx, by + dy, width, scaleX, scaleY, tilt, rgbSplit, paint, frontColor, wordAlpha)
                }
            }
        }
    }

    private fun drawByChar(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        wp: Float,
        ep: Float,
        revealMode: String,
        rgbSplit: Float,
        paint: Paint,
        color: Int,
        alpha: Float,
        effSec: Float,
        wordIdx: Int,
        rowOriginX: Float,
        rowWidth: Float,
    ) {
        val len = text.length
        if (len == 0) return
        val visibleChars = if (revealMode == "TYPEWRITER") {
            max(1, (len * SyncMath.clamp01(wp * 1.15f) + 0.5f).toInt()).coerceAtMost(len)
        } else {
            len
        }
        var cx = x
        val waveAmp = max(spec.reveal.waveAmpU, if (revealMode == "WAVE_POP") 3.2f else 0f) * u
        for (c in 0 until visibleChars) {
            charBuf[0] = text[c]
            val cw = paint.measureText(charBuf, 0, 1)
            val charPhase = SyncMath.clamp01(ep * 1.6f - c * 0.08f)
            var charDx = 0f
            var charDy = 0f
            var charTilt = 0f
            if (hasCurvePath && rowWidth > 1f) {
                val uChar = ((cx + cw * 0.5f - rowOriginX) / rowWidth).coerceIn(0f, 1f)
                MotionLyricPathMath.sample(
                    normalizedMode = cachedPathMode,
                    uNorm = uChar,
                    lineWidthPx = rowWidth,
                    curvature = spec.path.curvature,
                    waveCycles = spec.path.waveCycles,
                    phaseSpeed = spec.path.phaseSpeed,
                    effSec = effSec,
                    followTangent = spec.path.followTangent,
                    out = scratchPathSample,
                )
                charDx = scratchPathSample.xOffset
                charDy = scratchPathSample.yOffset
                charTilt = scratchPathSample.tangentDeg
            }
            val drawX = cx + charDx
            val cy = y + charDy + if (waveAmp > 0.01f) {
                sin(effSec * spec.reveal.waveFreq + wordIdx * 1.3f + c * 0.55f) * waveAmp
            } else {
                0f
            }
            val ca = alpha * (if (revealMode == "TYPEWRITER") 1f else SyncMath.smoothstep(charPhase))
            val rotated = abs(charTilt) > 0.05f
            if (rotated) {
                canvas.save()
                canvas.rotate(charTilt, drawX + cw * 0.5f, cy + (fm.ascent + fm.descent) * 0.5f)
            }
            if (rgbSplit > 0.25f) {
                paint.color = alphaOf(COL_RED_SPLIT, ca * 0.55f)
                canvas.drawText(charBuf, 0, 1, drawX - rgbSplit, cy, paint)
                paint.color = alphaOf(COL_CYAN_SPLIT, ca * 0.55f)
                canvas.drawText(charBuf, 0, 1, drawX + rgbSplit, cy, paint)
            }
            if (spec.fx.dropShadowAlpha > 0.01f) {
                paint.color = alphaOf(colShadow, spec.fx.dropShadowAlpha * ca)
                canvas.drawText(charBuf, 0, 1, drawX + spec.fx.dropShadowOffsetU * u, cy + spec.fx.dropShadowOffsetU * 1.25f * u, paint)
            }
            val strokeW = effectiveStrokeWidthPx()
            if (strokeW > 0.25f) {
                strokePaint.typeface = paint.typeface
                strokePaint.strokeWidth = strokeW * 2f
                strokePaint.color = alphaOf(colStroke, ca)
                canvas.drawText(charBuf, 0, 1, drawX, cy, strokePaint)
            }
            paint.color = alphaOf(color, ca)
            canvas.drawText(charBuf, 0, 1, drawX, cy, paint)
            if (rotated) canvas.restore()
            cx += cw
        }
    }

    private fun drawStyledWord(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        width: Float,
        scaleX: Float,
        scaleY: Float,
        tiltDeg: Float,
        rgbSplit: Float,
        paint: Paint,
        color: Int,
        alpha: Float,
    ) {
        val needsTransform = abs(scaleX - 1f) > 0.003f || abs(scaleY - 1f) > 0.003f || abs(tiltDeg) > 0.1f
        val drawX: Float
        val drawY: Float
        if (needsTransform) {
            canvas.save()
            canvas.translate(x + width * 0.5f, y)
            if (abs(tiltDeg) > 0.1f) canvas.rotate(tiltDeg)
            canvas.scale(scaleX, scaleY)
            drawX = -width * 0.5f
            drawY = 0f
        } else {
            drawX = x
            drawY = y
        }

        if (rgbSplit > 0.25f) {
            paint.color = alphaOf(COL_RED_SPLIT, alpha * 0.55f)
            canvas.drawText(text, drawX - rgbSplit, drawY, paint)
            paint.color = alphaOf(COL_CYAN_SPLIT, alpha * 0.55f)
            canvas.drawText(text, drawX + rgbSplit, drawY, paint)
        }

        val shA = spec.fx.dropShadowAlpha.coerceIn(0f, 1f)
        if (shA > 0.01f) {
            val off = spec.fx.dropShadowOffsetU * u
            if (spec.fx.hardShadow) {
                paint.color = alphaOf(colShadow, shA * alpha)
                canvas.drawText(text, drawX + off * 1.4f, drawY + off * 1.4f, paint)
            } else {
                paint.color = alphaOf(colShadow, shA * 0.55f * alpha)
                canvas.drawText(text, drawX + off * 1.25f, drawY + off * 1.6f, paint)
                paint.color = alphaOf(colShadow, shA * alpha)
                canvas.drawText(text, drawX + off * 0.5f, drawY + off * 0.72f, paint)
            }
        }

        val strokeW = effectiveStrokeWidthPx()
        if (strokeW > 0.25f) {
            strokePaint.typeface = paint.typeface
            strokePaint.strokeWidth = strokeW * 2f
            strokePaint.color = alphaOf(colStroke, alpha)
            canvas.drawText(text, drawX, drawY, strokePaint)
        }

        paint.color = alphaOf(color, alpha)
        canvas.drawText(text, drawX, drawY, paint)

        if (needsTransform) {
            canvas.restore()
        }
    }

    private fun drawActiveBloom(
        canvas: Canvas,
        bx: Float,
        by: Float,
        wordW: Float,
        beat: Float,
        bloomMul: Float,
        flashPeak: Float,
        fade: Float,
    ) {
        val cx = bx + wordW * 0.5f
        val cy = by - fSize * 0.32f
        val rBase = spec.fx.radialBloomAlpha.coerceIn(0f, 1f)
        if (rBase > 0.005f) {
            val bloomA = min(1f, max(beat * rBase * bloomMul, flashPeak * rBase)) * fade
            if (bloomA > 0.01f) {
                bloomRadialPaint.alpha = (bloomA * 255f).toInt()
                canvas.save()
                canvas.translate(cx, cy)
                canvas.scale(fSize * 0.14f + wordW * 0.12f, fSize * 1.18f)
                canvas.drawCircle(0f, 0f, 1f, bloomRadialPaint)
                canvas.restore()
            }
        }
        val fBase = spec.fx.linearFlareAlpha.coerceIn(0f, 1f)
        if (fBase > 0.005f) {
            val coreA = min(1f, max(beat * fBase * bloomMul, flashPeak * fBase)) * fade
            if (coreA > 0.01f) {
                flareStreakPaint.alpha = (coreA * 255f).toInt()
                canvas.save()
                canvas.translate(cx, cy)
                canvas.scale(max(1.2f, u * (spec.fx.linearFlareWidthU + beat * 1.5f)), fSize * 1.35f)
                canvas.drawRect(-1f, -1f, 1f, 1f, flareStreakPaint)
                canvas.restore()
            }
        }
    }

    private fun drawWordAccents(
        canvas: Canvas,
        bx: Float,
        by: Float,
        wordW: Float,
        ep: Float,
        beat: Float,
        fade: Float,
        seed: Long,
    ) {
        val list = spec.primitives
        val count = min(primitiveCount, list.size)
        val cx = bx + wordW * 0.5f
        val cy = by - fSize * 0.32f
        val baseRadius = max(fSize * 0.55f, wordW * 0.42f)
        val pEase = SyncMath.easeOutCubic(ep)
        val outFade = 1f - SyncMath.smoothstep(SyncMath.clamp01((ep - 0.18f) / 0.82f))

        for (pIdx in 0 until count) {
            val p = list[pIdx]
            val pType = primitiveTypes[pIdx]
            val col = primitivePrimaryColors[pIdx]
            val sec = primitiveSecondaryColors[pIdx]
            val beatBoost = if (p.beatReactive) 1f + beat * 0.30f else 1f
            val clampedSizeU = p.sizeU.coerceIn(1f, 32f)

            when (pType) {
                "ACTIVE_WORD_PILL" -> {
                    val pillA = SyncMath.clamp01(p.alpha * beatBoost) * fade
                    if (pillA <= 0.004f) continue
                    val padX = clampedSizeU * 0.72f * u
                    val padY = clampedSizeU * 0.32f * u
                    val r = p.cornerRadiusU.coerceIn(0f, 32f) * u
                    shapePaint.color = alphaOf(col, pillA)
                    scratchRect.set(
                        bx - padX,
                        by + fm.ascent - padY,
                        bx + wordW + padX,
                        by + fm.descent + padY,
                    )
                    canvas.drawRoundRect(scratchRect, r, r, shapePaint)
                }
                "WORD_BURST" -> {
                    if (ep >= 0.98f || outFade <= 0.004f) continue
                    val a = SyncMath.clamp01(p.alpha * beatBoost) * fade * outFade
                    if (a <= 0.004f) continue
                    val rays = p.count.coerceIn(4, 24)
                    val angleStep = (Math.PI * 2.0 / rays).toFloat()
                    val rotOffset = HashRand.f01(seed + 41L) * angleStep
                    val innerR = baseRadius * (0.35f + 0.72f * pEase)
                    val outerR = innerR + max(3f, clampedSizeU * u) * (1.15f - 0.85f * pEase)
                    linePaint.strokeWidth = max(1.2f, clampedSizeU * 0.24f * u * (1f - 0.55f * pEase))
                    for (r in 0 until rays) {
                        val ang = rotOffset + r * angleStep
                        val cosA = cos(ang)
                        val sinA = sin(ang)
                        linePaint.color = alphaOf(if (r % 2 == 0) col else sec, a)
                        canvas.drawLine(
                            cx + cosA * innerR,
                            cy + sinA * innerR,
                            cx + cosA * outerR,
                            cy + sinA * outerR,
                            linePaint,
                        )
                    }
                }
                "WORD_RIPPLE" -> {
                    if (ep >= 0.98f || outFade <= 0.004f) continue
                    val a = SyncMath.clamp01(p.alpha * beatBoost) * fade * outFade
                    if (a <= 0.004f) continue
                    val rings = p.count.coerceIn(1, 3)
                    for (k in 0 until rings) {
                        val rk = SyncMath.clamp01(ep * 1.15f - k * 0.14f)
                        if (rk <= 0.01f) continue
                        val re = SyncMath.easeOutCubic(rk)
                        val rad = baseRadius * (0.28f + 1.15f * re)
                        val ringA = a * (1f - rk)
                        if (ringA <= 0.004f) continue
                        linePaint.strokeWidth = max(1f, clampedSizeU * 0.22f * u * (1f - 0.65f * re))
                        linePaint.color = alphaOf(if (k == 0) col else sec, ringA)
                        canvas.drawCircle(cx, cy, rad, linePaint)
                    }
                }
            }
        }
    }

    private fun drawGhostTrail(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        wordW: Float,
        ep: Float,
        smear: Float,
        seed: Long,
        count: Int,
        beat: Float,
        fade: Float,
    ) {
        val headT = SyncMath.clamp01(ep / 0.24f)
        val head = fSize * spec.fx.ghostHeadTravel * smear * (1f - SyncMath.easeOutCubic(headT))
        val inA = SyncMath.smoothstep(SyncMath.clamp01(ep / 0.08f))
        val outA = 1f - SyncMath.smoothstep(SyncMath.clamp01((ep - 0.24f) / 0.72f))
        val life = inA * outA * fade * (spec.fx.ghostAlpha + 0.20f * beat)
        if (life <= 0.004f) return

        val decay = SyncMath.smoothstep(SyncMath.clamp01((ep - 0.20f) / 0.80f))
        val streak = fSize * spec.fx.ghostStreakSpread * smear * (1f - 0.65f * decay)
        val jitterAmp = (1f - headT) * spec.fx.ghostJitterU * u
        val halfW = wordW * 0.5f
        val denom = max(1, count - 1).toFloat()

        var k = count - 1
        while (k >= 0) {
            val kf = k / denom
            val sd = seed + k.toLong() * 1013L + 17L
            val flicker = 0.84f + 0.32f * HashRand.f01(sd)
            val ga = life * (1f - 0.70f * kf) * flicker
            if (ga > 0.004f) {
                val jx = (HashRand.f01(sd + 5L) - 0.5f) * jitterAmp
                val jy = (HashRand.f01(sd + 11L) - 0.5f) * spec.fx.ghostJitterU * u
                val gx = x + head + kf * streak + jx
                val sx = 1f - spec.fx.ghostScaleDecay * kf
                ghostPaint.color = alphaOf(ghostColors[k], ga)
                canvas.save()
                canvas.translate(gx + halfW, y + jy)
                canvas.scale(sx, 1f)
                canvas.drawText(text, -halfW, 0f, ghostPaint)
                canvas.restore()
            }
            k--
        }
    }

    private fun drawExitEcho(canvas: Canvas, pos: Long, dx: Float, dy: Float, color: Int, alpha: Float) {
        if (alpha <= 0.004f) return
        for (i in 0 until wordCount) {
            val w = words[i]
            if (pos >= w.startMs) {
                boldPaint.color = alphaOf(color, alpha)
                canvas.drawText(w.text, wx[i] + dx, wy[i] + dy, boldPaint)
            } else {
                regPaint.color = alphaOf(color, alpha * 0.55f)
                canvas.drawText(w.text, wx[i] + dx + (boldW[i] - regW[i]) * 0.5f, wy[i] + dy, regPaint)
            }
        }
    }

    private fun drawContextLines(
        canvas: Canvas,
        previousLines: List<CaptionLine>,
        currentLine: CaptionLine,
        maxCount: Int,
        fade: Float,
    ) {
        var drawn = 0
        var idx = previousLines.lastIndex
        while (idx >= 0 && drawn < maxCount) {
            val prev = previousLines[idx]
            idx--
            if (prev.startTimeUs == currentLine.startTimeUs && prev.text == currentLine.text) continue
            drawn++
            val a = fade * (0.28f / drawn)
            regPaint.color = alphaOf(colUpcoming, a)
            val y = blockTop - drawn * lineH * 0.92f
            if (y > fSize) {
                val raw = prev.text
                if (!spec.uppercase) {
                    canvas.drawText(raw, blockLeft, y, regPaint)
                } else {
                    var cx = blockLeft
                    for (ci in 0 until raw.length) {
                        val ch = raw[ci]
                        charBuf[0] = if (ch in 'a'..'z') (ch.code - 32).toChar() else ch
                        canvas.drawText(charBuf, 0, 1, cx, y, regPaint)
                        cx += regPaint.measureText(charBuf, 0, 1)
                        if (cx > vw) break
                    }
                }
            }
        }
    }

    private fun drawBundledTexture(canvas: Canvas, fade: Float) {
        val bmp = textureBitmap ?: return
        if (bmp.isRecycled) return
        val a = spec.fx.bundledTextureAlpha.coerceIn(0f, 1f) * fade
        if (a <= 0.005f) return
        texturePaint.alpha = (a * 255f).toInt()
        scratchRect.set(0f, 0f, vw.toFloat(), vh.toFloat())
        canvas.drawBitmap(bmp, null, scratchRect, texturePaint)
    }

    private fun drawPrimitives(
        canvas: Canvas,
        targetLayer: String,
        pos: Long,
        fade: Float,
        beat: Float,
        effSec: Float,
        line: CaptionLine,
    ) {
        val list = spec.primitives
        val count = min(primitiveCount, list.size)
        for (pIdx in 0 until count) {
            val p = list[pIdx]
            if (!p.layer.equals(targetLayer, ignoreCase = true)) continue
            val col = primitivePrimaryColors[pIdx]
            val sec = primitiveSecondaryColors[pIdx]
            val beatBoost = if (p.beatReactive) 1f + beat * 0.35f else 1f
            val a = SyncMath.clamp01(p.alpha * beatBoost) * fade
            if (a <= 0.004f) continue

            when (primitiveTypes[pIdx]) {
                "SCRIM" -> {
                    scrimPaint.alpha = (a * 255f).toInt()
                    canvas.save()
                    canvas.translate(0f, scrimTop)
                    canvas.scale(vw.toFloat(), scrimH)
                    canvas.drawRect(0f, 0f, 1f, 1f, scrimPaint)
                    canvas.restore()
                }
                "BACKDROP_PILL" -> {
                    shapePaint.color = alphaOf(col, a)
                    val pad = 8f * u
                    scratchRect.set(
                        max(0f, blockLeft - pad),
                        max(0f, blockTop - pad),
                        min(vw.toFloat(), blockLeft + maxLineW + pad),
                        min(vh.toFloat(), blockBottom + pad),
                    )
                    val r = p.cornerRadiusU * u
                    canvas.drawRoundRect(scratchRect, r, r, shapePaint)
                }
                "GRID" -> {
                    val step = max(8f, p.spacingU * u)
                    linePaint.strokeWidth = max(0.8f, 0.7f * u)
                    linePaint.color = alphaOf(col, a)
                    var gx = 0f
                    while (gx <= vw) {
                        canvas.drawLine(gx, scrimTop, gx, scrimTop + scrimH, linePaint)
                        gx += step
                    }
                    var gy = scrimTop
                    while (gy <= scrimTop + scrimH) {
                        canvas.drawLine(0f, gy, vw.toFloat(), gy, linePaint)
                        gy += step
                    }
                }
                "LED_MATRIX" -> {
                    val step = max(6f, p.spacingU * u)
                    val radius = max(1f, p.sizeU * 0.22f * u)
                    shapePaint.color = alphaOf(col, a)
                    var gy = scrimTop + step * 0.5f
                    while (gy < scrimTop + scrimH) {
                        var gx = blockLeft
                        while (gx < blockLeft + maxLineW) {
                            canvas.drawCircle(gx, gy, radius, shapePaint)
                            gx += step
                        }
                        gy += step
                    }
                }
                "WAVEFORM" -> {
                    val bars = p.count.coerceIn(6, 48)
                    val barW = max(1.5f, (maxLineW / bars) * 0.55f)
                    val step = maxLineW / bars
                    val baseY = blockBottom + (6f + p.yOffsetU) * u
                    val maxH = max(4f, p.heightU * u) * (0.45f + 0.55f * beat)
                    for (b in 0 until bars) {
                        val hFrac = 0.2f + 0.8f * abs(sin(effSec * 5.2f + b * 0.65f + HashRand.f01(b.toLong() + 11L) * 3f))
                        val bh = maxH * hFrac
                        shapePaint.color = alphaOf(lerpColor(col, sec, b / bars.toFloat()), a)
                        val bx = blockLeft + b * step
                        scratchRect.set(bx, baseY - bh * 0.5f, bx + barW, baseY + bh * 0.5f)
                        canvas.drawRoundRect(scratchRect, barW * 0.5f, barW * 0.5f, shapePaint)
                    }
                }
                "PARTICLES" -> {
                    val count = p.count.coerceIn(4, 48)
                    val rBase = max(1f, p.sizeU * 0.25f * u)
                    for (k in 0 until count) {
                        val sd = k.toLong() * 7919L + 31L
                        val px = HashRand.f01(sd) * vw
                        val speedY = 18f + HashRand.f01(sd + 3L) * 44f
                        val py = ((HashRand.f01(sd + 7L) * vh + effSec * speedY * u) % vh)
                        shapePaint.color = alphaOf(lerpColor(col, sec, HashRand.f01(sd + 13L)), a * (0.4f + 0.6f * HashRand.f01(sd + 19L)))
                        canvas.drawCircle(px, py, rBase * (0.6f + 0.8f * HashRand.f01(sd + 23L)), shapePaint)
                    }
                }
                "DIVIDER_LINE" -> {
                    linePaint.strokeWidth = max(1f, p.sizeU * 0.18f * u)
                    linePaint.color = alphaOf(col, a)
                    val ly = blockTop - (6f + p.yOffsetU) * u
                    val lp = SyncMath.lineProgress(pos, line)
                    canvas.drawLine(blockLeft, ly, blockLeft + maxLineW * SyncMath.easeOutCubic(lp), ly, linePaint)
                }
                "STAMP" -> {
                    if (p.text.isNotEmpty()) {
                        stampPaint.textSize = max(6f, p.sizeU * u)
                        stampPaint.color = alphaOf(col, a)
                        val sy = max(stampPaint.textSize + 2f * u, blockTop - (5f + p.yOffsetU) * u)
                        canvas.drawText(p.text, blockLeft, sy, stampPaint)
                    }
                }
                "REDACT_BAR" -> {
                    shapePaint.color = alphaOf(col, a)
                    val barY = blockTop + p.yOffsetU * u
                    scratchRect.set(blockLeft, barY, blockLeft + maxLineW, barY + p.heightU * u)
                    canvas.drawRect(scratchRect, shapePaint)
                }
            }
        }
    }

    private fun drawPostFx(canvas: Canvas, fade: Float, effSec: Float) {
        if (spec.fx.scanlineAlpha > 0.005f) {
            val step = max(3f, spec.fx.scanlineSpacingU * u)
            linePaint.strokeWidth = max(1f, 0.8f * u)
            linePaint.color = alphaOf(Color.BLACK, spec.fx.scanlineAlpha * fade)
            var y = (effSec * 12f * u) % step
            while (y < vh) {
                canvas.drawLine(0f, y, vw.toFloat(), y, linePaint)
                y += step
            }
        }
        if (spec.fx.grainAlpha > 0.005f && grainPaint.shader != null) {
            grainPaint.alpha = (SyncMath.clamp01(spec.fx.grainAlpha) * fade * 255f).toInt()
            canvas.drawRect(0f, 0f, vw.toFloat(), vh.toFloat(), grainPaint)
        }
    }

    private fun applyEasing(t: Float, easing: String, overshoot: Float): Float =
        when (easing) {
            "QUART" -> SyncMath.easeOutQuart(t)
            "EXPO" -> SyncMath.easeOutExpo(t)
            "SMOOTHSTEP" -> SyncMath.smoothstep(t)
            "DAMPED" -> SyncMath.damped(t, overshoot)
            "SPRING" -> easeSpring(t, spec.reveal.springStiffness, spec.reveal.springDamping)
            "BACK_OUT" -> easeBackOut(t, spec.reveal.backOvershoot)
            else -> SyncMath.easeOutCubic(t)
        }

    private fun easeSpring(tRaw: Float, stiffnessRaw: Float, dampingRaw: Float): Float {
        val t = SyncMath.clamp01(tRaw)
        if (t <= 0f) return 0f
        if (t >= 1f) return 1f
        val k = stiffnessRaw.coerceIn(20f, 600f)
        val c = dampingRaw.coerceIn(2f, 60f)
        val omega0 = sqrt(k)
        val zeta = c / (2f * omega0)
        val raw = if (zeta < 0.999f) {
            val omegaD = omega0 * sqrt(1f - zeta * zeta)
            val env = exp(-zeta * omega0 * t)
            1f - env * (cos(omegaD * t) + (zeta * omega0 / omegaD) * sin(omegaD * t))
        } else {
            val env = exp(-omega0 * t)
            1f - env * (1f + omega0 * t)
        }
        // Smoothly settle tail over [0.85..1.0] so there is zero pop at t = 1.
        val tail = SyncMath.smoothstep(SyncMath.clamp01((t - 0.85f) / 0.15f))
        return raw + (1f - raw) * tail
    }

    private fun easeBackOut(tRaw: Float, overshootRaw: Float): Float {
        val t = SyncMath.clamp01(tRaw)
        if (t <= 0f) return 0f
        if (t >= 1f) return 1f
        val s = overshootRaw.coerceIn(0.5f, 4.0f)
        val u1 = t - 1f
        return 1f + u1 * u1 * ((s + 1f) * u1 + s)
    }

    // =========================================================================
    // Line Build & Balanced Layout (runs only on line or viewport change)
    // =========================================================================

    private fun rebuildLine(line: CaptionLine) {
        var list: List<CaptionWord> = emptyList()
        val src = line.words
        if (src.isNotEmpty()) {
            val tmp = ArrayList<CaptionWord>(src.size)
            for (i in src.indices) {
                val w = src[i]
                val trimmed = w.text.trim()
                if (trimmed.isEmpty()) continue
                val formatted = if (spec.uppercase) trimmed.uppercase(Locale.ROOT) else trimmed
                tmp.add(if (formatted == w.text) w else w.copy(text = formatted))
            }
            list = tmp
        }
        if (list.isEmpty()) {
            list = synthesizeWords(line)
        }
        words = list
        wordCount = list.size
        ensureCapacity(wordCount)
        for (i in 0 until wordCount) {
            val w = list[i]
            wSeed[i] = w.id.hashCode().toLong() * 31L + w.text.hashCode().toLong() + i.toLong() * 131L
        }
        layoutDirty = true
    }

    private fun synthesizeWords(line: CaptionLine): List<CaptionWord> {
        val trimmed = line.text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val parts = trimmed.split(WHITESPACE)
        val count = parts.size
        if (count == 0) return emptyList()
        val totalUs = max(max(0L, line.endTimeUs - line.startTimeUs), count.toLong())
        val out = ArrayList<CaptionWord>(count)
        for (i in 0 until count) {
            val s = line.startTimeUs + (totalUs * i.toLong()) / count.toLong()
            val e = line.startTimeUs + (totalUs * (i + 1L)) / count.toLong()
            val txt = if (spec.uppercase) parts[i].uppercase(Locale.ROOT) else parts[i]
            out.add(CaptionWord("motion_syn_$i", txt, s, max(s + 1L, e)))
        }
        return out
    }

    private fun ensureCapacity(needed: Int) {
        if (needed <= cap) return
        val newCap = max(needed, 16)
        cap = newCap
        boldW = FloatArray(newCap)
        regW = FloatArray(newCap)
        wx = FloatArray(newCap)
        wy = FloatArray(newCap)
        wSmear = FloatArray(newCap)
        wSeed = LongArray(newCap)
        xRel = FloatArray(newCap)
        lineOf = IntArray(newCap)
    }

    private fun measureAt(size: Float): Float {
        regPaint.textSize = size
        boldPaint.textSize = size
        ghostPaint.textSize = size
        strokePaint.textSize = size
        var widest = 0f
        for (i in 0 until wordCount) {
            val t = words[i].text
            val bw = boldPaint.measureText(t)
            boldW[i] = bw
            regW[i] = regPaint.measureText(t)
            if (bw > widest) widest = bw
        }
        spaceW = max(boldPaint.measureText(" "), size * 0.22f)
        return widest
    }

    private fun wrapGreedy(limit: Float): Int {
        var row = 0
        var x = 0f
        for (i in 0 until wordCount) {
            val bw = boldW[i]
            if (x > 0f && x + spaceW + bw > limit) {
                row++
                x = 0f
            }
            if (x > 0f) x += spaceW
            lineOf[i] = row
            xRel[i] = x
            x += bw
            if (row < lineW.size) lineW[row] = x
        }
        return row + 1
    }

    private fun rebuildLayout() {
        if (wordCount == 0 || vw <= 0 || vh <= 0) {
            fSize = 0f
            return
        }
        val lMargin = spec.leftMargin.coerceIn(0.04f, 0.30f)
        val rMargin = spec.rightMargin.coerceIn(0.04f, 0.30f)
        val maxLines = spec.maxLines.coerceIn(1, MAX_LINES_HARD)
        val x0 = vw * lMargin
        val maxW = max(1f, vw * (1f - lMargin - rMargin))
        val maxBlockH = vh * 0.32f
        val lhMul = spec.lineHeightMul.coerceIn(1.0f, 1.55f)

        var size = u * spec.baseSizeU.coerceIn(14f, 56f) * when {
            wordCount <= 3 -> 1.15f
            wordCount <= 6 -> 1.00f
            wordCount <= 10 -> 0.86f
            else -> 0.74f
        }

        var tries = 0
        var lines: Int
        var widest: Float
        while (true) {
            widest = measureAt(size)
            lines = if (widest <= maxW) wrapGreedy(maxW) else maxLines + 1
            var fits = lines <= maxLines
            if (fits) {
                boldPaint.getFontMetrics(fm)
                val blockH = (lines - 1) * size * lhMul + (fm.descent - fm.ascent)
                fits = blockH <= maxBlockH
            }
            if (fits || tries >= 48) break
            size *= if (widest > maxW) min(0.94f, (maxW / widest) * 0.985f) else 0.93f
            tries++
        }
        if (lines > maxLines) lines = wrapGreedy(maxW)

        if (spec.balancedWrap && lines > 1) {
            var lo = widest
            var hi = maxW
            for (step in 0 until 8) {
                val mid = (lo + hi) * 0.5f
                if (wrapGreedy(mid) <= lines) hi = mid else lo = mid
            }
            lines = wrapGreedy(hi)
        }

        linesUsed = lines
        fSize = size
        boldPaint.getFontMetrics(fm)
        lineH = size * lhMul
        val bottomY = vh * spec.bottomY.coerceIn(0.25f, 0.92f)
        val lastBase = bottomY - fm.descent
        val firstBase = lastBase - (lines - 1) * lineH
        val roomDiv = max(1f, size * (spec.fx.ghostHeadTravel + spec.fx.ghostStreakSpread))

        val align = spec.alignment.uppercase(Locale.ROOT)
        maxLineW = 0f
        for (r in 0 until min(lines, lineW.size)) {
            if (lineW[r] > maxLineW) maxLineW = lineW[r]
        }

        for (i in 0 until wordCount) {
            val row = lineOf[i]
            val rw = if (row < lineW.size) lineW[row] else maxLineW
            val rowStartX = when (align) {
                "CENTER" -> x0 + (maxW - rw) * 0.5f
                "RIGHT" -> x0 + (maxW - rw)
                else -> x0
            }
            if (row < lineStartX.size) lineStartX[row] = rowStartX
            wx[i] = rowStartX + xRel[i]
            wy[i] = firstBase + row * lineH
            wSmear[i] = SyncMath.clamp01((vw - (wx[i] + boldW[i])) / roomDiv)
        }

        blockLeft = when (align) {
            "CENTER" -> x0 + (maxW - maxLineW) * 0.5f
            "RIGHT" -> x0 + (maxW - maxLineW)
            else -> x0
        }
        blockTop = firstBase + fm.ascent
        blockBottom = bottomY
        scrimTop = max(0f, blockTop - 22f * u)
        val scrimBottom = min(vh.toFloat(), blockBottom + 16f * u)
        scrimH = max(1f, scrimBottom - scrimTop)
    }
}
