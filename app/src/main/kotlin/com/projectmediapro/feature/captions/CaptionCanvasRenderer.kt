package com.projectmediapro.feature.captions

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import java.io.File
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.projectmediapro.app.playback.CaptionFrameSource
import com.projectmediapro.core.model.BeatMarker
import com.projectmediapro.core.model.LyricDanceSettings
import com.projectmediapro.core.model.LyricMetaphorAnalyzer
import com.projectmediapro.core.model.LyricMotif
import com.projectmediapro.core.model.MotionCurves
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

private const val ARGB_WHITE: Int = -1
private const val GLASS_DEFAULT_ALPHA_255: Float = 135f
private const val HERO_POP_MS: Float = 190f
private const val MAX_SHADOW_BLUR_PX: Float = 25f
private const val MIN_WRAP_TEXT_PX: Float = 12f
private const val PAUSE_ALPHA_FLOOR: Float = 0.28f
private const val ARGB_CYAN: Int = 0xFF22E5FF.toInt()
private const val ARGB_MAGENTA: Int = 0xFFFF2BD6.toInt()
private const val ARGB_PANEL: Int = 0xFF0E1526.toInt()

/** Cached, once-per-line metaphor read: subtle speed skew, buoyancy, bass thump, warm halo. */
private class MetaphorFeel(
    val skew: Float,
    val buoyancy: Float,
    val thump: Float,
    val halo: Float
)

/** Everything measured for one caption line at one frame size. Rebuilt only when the key changes. */
private class LineLayout(
    val line: CaptionLine,
    val widthPx: Int,
    val heightPx: Int,
    val fontScale: Float,
    val yFraction: Float,
    val upper: Boolean,
    val lower: Boolean,
    val templateId: CaptionTemplateId,
    val typeface: Typeface,
    val primaryArgb: Int,
    val count: Int,
    val texts: Array<String>,
    val startUs: LongArray,
    val endUs: LongArray,
    val x: FloatArray,
    val w: FloatArray,
    val row: IntArray,
    val heroMaxScale: FloatArray,
    val sizePx: Float,
    val rowScale: Float,
    val rowCount: Int,
    val rowBaseline: FloatArray,
    val heroBaseline: Float,
    val ascent: Float,
    val descent: Float,
    val blockLeft: Float,
    val blockTop: Float,
    val blockRight: Float,
    val blockBottom: Float,
    val feel: MetaphorFeel,
    val gradient: Shader?,
    val glassShader: Shader?
) {
    val widthF: Float = widthPx.toFloat()

    fun matches(
        otherLine: CaptionLine,
        otherWidth: Int,
        otherHeight: Int,
        otherFontScale: Float,
        otherYFraction: Float,
        otherUpper: Boolean,
        otherLower: Boolean,
        otherTemplate: CaptionTemplateId,
        otherTypeface: Typeface,
        otherPrimary: Int
    ): Boolean =
        line === otherLine &&
            widthPx == otherWidth &&
            heightPx == otherHeight &&
            fontScale == otherFontScale &&
            yFraction == otherYFraction &&
            upper == otherUpper &&
            lower == otherLower &&
            templateId == otherTemplate &&
            typeface === otherTypeface &&
            primaryArgb == otherPrimary
}

/**
 * Draws the active kinetic caption line onto any android.graphics.Canvas (live preview and
 * export share this path). All Paint / RectF / Path objects are allocated once here; the
 * per-frame path only does arithmetic, canvas transforms and drawText.
 *
 * Time handling: captions appear at `start + document.globalOffsetUs`. Nothing reads a wall
 * clock, so a frozen [positionMs] (paused playback) redraws the identical frame.
 */
class CaptionCanvasRenderer(
    private val allowedFontsRoot: File? = null,
) : CaptionFrameSource {

    @Volatile private var document: CaptionDocument? = null
    @Volatile private var danceSettings: LyricDanceSettings = LyricDanceSettings()
    @Volatile private var danceGain: Float = 1f
    @Volatile private var speedResolver: ((Long) -> Float)? = null
    @Volatile private var detectedBpm: Float? = null

    private val revisionState = MutableStateFlow(0L)

    /** Bumps whenever the document, dance settings or typeface change, so a paused preview can redraw. */
    val revision: StateFlow<Long> = revisionState.asStateFlow()

    private val drawLock = Any()

    // ---- Pre-allocated drawing objects (allocated once on first draw, never per-frame) ----
    private val fillPaint: Paint by lazy(LazyThreadSafetyMode.NONE) { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val strokePaint: Paint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
    }
    private val auxPaint: Paint by lazy(LazyThreadSafetyMode.NONE) { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val shapePaint: Paint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    }
    private val borderPaint: Paint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    }
    private val rectA: RectF by lazy(LazyThreadSafetyMode.NONE) { RectF() }
    private val rectB: RectF by lazy(LazyThreadSafetyMode.NONE) { RectF() }
    private val rectC: RectF by lazy(LazyThreadSafetyMode.NONE) { RectF() }
    private val fontMetrics: Paint.FontMetrics by lazy(LazyThreadSafetyMode.NONE) { Paint.FontMetrics() }
    private val fontFaces: Array<Typeface> by lazy { buildFontFaces() }

    private var cachedLayoutPrimary: LineLayout? = null
    private var cachedLayoutSecondary: LineLayout? = null
    private var cachedCustomFontPath: String? = null
    private var cachedFileTypeface: Typeface? = null
    private var scratchDx = 0f
    private var scratchDy = 0f

    // ---- Lazy custom cinematic reference templates (guarded by drawLock) ----
    private var customIdeSpotlight: CodeIdeKineticTemplate? = null
    private var customIdeMultiplayer: CodeIdeKineticTemplate? = null
    private var customIdeMacro: CodeIdeKineticTemplate? = null
    private var customIdeBridge: CodeIdeKineticTemplate? = null
    private var customCrimsonCutout: CrimsonCutoutDuotoneTemplate? = null
    private var customEditorialCollage: EditorialCollageTemplate? = null
    private var customGrungeFlash: GrungeFlashTemplate? = null
    private var customMistyStack: MistyWordStackTemplate? = null
    private var customRgbMonitor: RgbMonitorEditorialTemplate? = null
    private var customMatteWindow: MatteWindowTemplate? = null
    private var customCrimsonDome: CrimsonDomeRainTemplate? = null
    private var customThermalReceipt: ThermalReceiptTemplate? = null
    private var customSplitFlapBoard: SplitFlapBoardTemplate? = null
    private var customRisographOverprint: RisographOverprintTemplate? = null
    private var customDraftingBlueprint: DraftingBlueprintTemplate? = null
    private var customCassetteJCard: CassetteJCardTemplate? = null
    private var customTransitLedStrip: TransitLedStripTemplate? = null
    private var customVinylTurntable3D: VinylTurntable3DTemplate? = null
    private var customChromeMonolith3D: ChromeMonolith3DTemplate? = null
    private var customClockworkGear3D: ClockworkGear3DTemplate? = null
    private var customAnalogTape3D: AnalogTape3DTemplate? = null
    private var customSpeechCadenceEssay: SpeechCadenceEssayTemplate? = null
    private var customRefractGlassLyric: RefractGlassLyricTemplate? = null
    private var customWireDeskDispatch: WireDeskDispatchTemplate? = null
    private var customKineticRedactReveal: KineticRedactRevealTemplate? = null
    private var customChapterIndexCard: ChapterIndexCardTemplate? = null
    private var customPulseWaveLyric: PulseWaveLyricTemplate? = null
    private var customShutterDragSerif: ShutterDragLyricTemplate? = null
    private var customMotionLyric: MotionLyricTemplate? = null
    private var singScrollRenderer: SingScrollLyricRenderer? = null
    private var ambientInterludeRenderer: AmbientInterludeStageRenderer? = null
    private var cachedPreparedLineRef: CaptionLine? = null
    private var cachedPreparedLine: CaptionLine? = null

    // ---- Per-frame scratch state (valid only inside drawFrame, guarded by drawLock) ----
    private var fPosMs = 0f
    private var fSpeed = 1f
    private var fAnimRate = 1f
    private var fTempoScale = 1f
    private var fLineDurMs = 1_000f
    private var fPacingMode = LyricsPacingMode.SPEECH
    private var fLocalUs = 0L
    private var fLineElapsedMs = 0f
    private var fExitFade = 1f
    private var fExitDrift = 0f
    private var fLineEntAlpha = 1f
    private var fLineEntCurved = 1f
    private var fBeat = 0f
    private var fGain = 1f
    private var fPrimary = ARGB_WHITE
    private var fAccent = ARGB_WHITE
    private var fGlow = ARGB_WHITE
    private var fActive = -1
    private var fLastPast = -1
    private var fCrest = 0f
    private var fJitterDy = 0f
    private var fLocalScale = 1f


    // ------------------------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------------------------

    fun updateDocument(document: CaptionDocument?) {
        this.document = normalizeDocument(document)
        revisionState.update { it + 1L }
    }

    fun updateDanceSettings(settings: LyricDanceSettings) {
        danceSettings = settings
        danceGain = resolveDanceGain(settings)
        synchronized(drawLock) {
            cachedLayoutPrimary = null
            cachedLayoutSecondary = null
        }
        revisionState.update { it + 1L }
    }

    /**
     * Supplies instantaneous playback speed (including speed ramps) at timeline [positionMs]
     * so all caption animations stay locked to clip speed and sync offset.
     */
    fun updateSpeedResolver(resolver: ((Long) -> Float)?) {
        speedResolver = resolver
        revisionState.update { it + 1L }
    }

    /**
     * Supplies detected song beat markers so lyric animation windows scale automatically to the
     * track's true BPM in both live preview and Media3 export.
     */
    fun updateBeatMarkers(markers: List<BeatMarker>) {
        val times = LongArray(markers.size) { markers[it].timeMs }
        val nextBpm = LyricTempoResolver.estimateBpmFromBeatTimesMs(times)
        if (detectedBpm != nextBpm) {
            detectedBpm = nextBpm
            revisionState.update { it + 1L }
        }
    }

    fun release() {
        synchronized(drawLock) {
            customIdeSpotlight?.release(); customIdeSpotlight = null
            customIdeMultiplayer?.release(); customIdeMultiplayer = null
            customIdeMacro?.release(); customIdeMacro = null
            customIdeBridge?.release(); customIdeBridge = null
            customCrimsonCutout?.release(); customCrimsonCutout = null
            customEditorialCollage?.release(); customEditorialCollage = null
            customGrungeFlash?.release(); customGrungeFlash = null
            customMistyStack?.release(); customMistyStack = null
            customRgbMonitor?.release(); customRgbMonitor = null
            customMatteWindow?.release(); customMatteWindow = null
            customCrimsonDome?.release(); customCrimsonDome = null
            customThermalReceipt?.release(); customThermalReceipt = null
            customSplitFlapBoard?.release(); customSplitFlapBoard = null
            customRisographOverprint?.release(); customRisographOverprint = null
            customDraftingBlueprint?.release(); customDraftingBlueprint = null
            customCassetteJCard?.release(); customCassetteJCard = null
            customTransitLedStrip?.release(); customTransitLedStrip = null
            customVinylTurntable3D?.release(); customVinylTurntable3D = null
            customChromeMonolith3D?.release(); customChromeMonolith3D = null
            customClockworkGear3D?.release(); customClockworkGear3D = null
            customAnalogTape3D?.release(); customAnalogTape3D = null
            customSpeechCadenceEssay?.release(); customSpeechCadenceEssay = null
            customRefractGlassLyric?.release(); customRefractGlassLyric = null
            customWireDeskDispatch?.release(); customWireDeskDispatch = null
            customKineticRedactReveal?.release(); customKineticRedactReveal = null
            customChapterIndexCard?.release(); customChapterIndexCard = null
            customPulseWaveLyric?.release(); customPulseWaveLyric = null
            customShutterDragSerif?.release(); customShutterDragSerif = null
            customMotionLyric?.release(); customMotionLyric = null
            singScrollRenderer?.release(); singScrollRenderer = null
            ambientInterludeRenderer = null
            cachedLayoutPrimary = null
            cachedLayoutSecondary = null
            cachedPreparedLineRef = null
            cachedPreparedLine = null
        }
    }

    override fun drawFrame(canvas: Canvas, widthPx: Int, heightPx: Int, positionMs: Long): Boolean {
        return drawFrame(canvas, widthPx, heightPx, positionMs, 0f)
    }

    fun drawFrame(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        positionMs: Long,
        beatGlow: Float
    ): Boolean {
        val doc = document ?: return false
        if (widthPx <= 0 || heightPx <= 0 || positionMs < 0L) return false
        val clampedBeat = KineticMotion.clamp01(beatGlow)
        return synchronized(drawLock) {
            renderLocked(canvas, doc, widthPx, heightPx, positionMs, clampedBeat)
        }
    }

    private fun normalizeDocument(raw: CaptionDocument?): CaptionDocument? {
        if (raw == null) return null
        val sourceLines = if (raw.lines.isEmpty() && raw.rawWords.isNotEmpty()) {
            LyricsPacingEngine.buildLines(raw.rawWords, raw.style)
        } else {
            raw.lines
        }
        if (sourceLines.isEmpty()) {
            return if (sourceLines === raw.lines) raw else raw.copy(lines = sourceLines)
        }
        val polished = CaptionDisplaySanitizer.polishLinesForDisplay(
            lines = sourceLines,
            templateId = raw.style.templateId,
        )
        return if (polished === raw.lines) raw else raw.copy(lines = polished)
    }

    // ------------------------------------------------------------------------------------
    // Frame orchestration
    // ------------------------------------------------------------------------------------

    private fun renderLocked(
        canvas: Canvas,
        doc: CaptionDocument,
        widthPx: Int,
        heightPx: Int,
        positionMs: Long,
        beatGlow: Float
    ): Boolean {
        val lines = doc.lines
        if (lines.isEmpty()) return false

        val localUs = positionMs * 1000L - doc.globalOffsetUs
        val style = doc.style
        val resolvedSpeed = (speedResolver?.invoke(positionMs) ?: 1f).coerceIn(0.25f, 4f)

        val hasCustomMotionPack = !style.customMotionPackPath.isNullOrBlank()
        if (!hasCustomMotionPack && customMotionLyric != null) {
            customMotionLyric?.release()
            customMotionLyric = null
        }

        // Multi-line Apple Music Sing vertical scroll renders across inter-line pauses too
        if (!hasCustomMotionPack && style.templateId == CaptionTemplateId.SING_SCROLL) {
            val spec = KineticLyricTemplates.specFor(style.templateId)
            val face = resolveFileTypeface(style.customFontPath) ?: fontFaces[spec.font.ordinal]
            val approxIdx = findLineIndex(lines, localUs).let { found ->
                if (found >= 0) {
                    found
                } else {
                    var nearest = 0
                    for (i in lines.indices) {
                        if (lines[i].startTimeUs <= localUs) nearest = i else break
                    }
                    nearest
                }
            }
            val medianWordMs = LyricTempoResolver.estimateMedianWordMs(lines, approxIdx)
            val tempoScale = LyricTempoResolver.tempoScale(detectedBpm, medianWordMs, resolvedSpeed)
            val renderer = singScrollRenderer ?: SingScrollLyricRenderer().also { singScrollRenderer = it }
            return withUserTransform(canvas, style, widthPx, heightPx) {
                renderer.draw(
                    canvas = canvas,
                    lines = lines,
                    style = style,
                    spec = spec,
                    face = face,
                    widthPx = widthPx,
                    heightPx = heightPx,
                    localUs = localUs,
                    tempoScale = tempoScale,
                    beatGlow = beatGlow,
                    danceGain = danceGain,
                )
            }
        }

        val lineIndex = findLineIndex(lines, localUs)
        if (lineIndex < 0) {
            if (hasCustomMotionPack) return false
            if (isCustomCinematicTemplate(style.templateId)) {
                val idleMs = (localUs / 1_000L).coerceAtLeast(0L)
                val previousLines = collectPreviousLines(lines, localUs)
                var nearestIdx = 0
                for (i in lines.indices) {
                    if (lines[i].startTimeUs <= localUs) nearestIdx = i else break
                }
                val localMedianWordMs = LyricTempoResolver.estimateMedianWordMs(lines, nearestIdx)
                val pacingMode = LyricTempoResolver.resolveEffectivePacingMode(style, detectedBpm, localMedianWordMs)
                return withUserTransform(canvas, style, widthPx, heightPx) {
                    renderCustomIdleLocked(
                        templateId = style.templateId,
                        canvas = canvas,
                        widthPx = widthPx,
                        heightPx = heightPx,
                        localMs = idleMs,
                        beatGlow = beatGlow,
                        previousLines = previousLines,
                        playbackSpeed = resolvedSpeed,
                        pacingMode = pacingMode,
                    )
                }
            }
            return false
        }

        val line = lines[lineIndex]
        val localMedianWordMs = LyricTempoResolver.estimateMedianWordMs(lines, lineIndex)
        val pacingMode = LyricTempoResolver.resolveEffectivePacingMode(style, detectedBpm, localMedianWordMs)
        val tempoScale = LyricTempoResolver.tempoScale(detectedBpm, localMedianWordMs, resolvedSpeed)

        val motionPackPath = style.customMotionPackPath
        if (!motionPackPath.isNullOrBlank()) {
            val t = customMotionLyric ?: MotionLyricTemplate().also { customMotionLyric = it }
            if (t.loadPackIfNeeded(motionPackPath)) {
                val preparedLine = ensureWordsForLine(line)
                val localMs = localUs / 1_000L
                val previousLines = collectPreviousLines(lines, localUs)
                return withUserTransform(canvas, style, widthPx, heightPx) {
                    t.draw(
                        canvas = canvas,
                        widthPx = widthPx,
                        heightPx = heightPx,
                        positionMs = localMs,
                        beatGlow = beatGlow,
                        line = preparedLine,
                        playbackSpeed = resolvedSpeed,
                        pacingMode = pacingMode,
                        previousLines = previousLines,
                        fallbackTypeface = resolveFileTypeface(style.customFontPath),
                        colorOverrides = style.motionPackColors,
                        phasePresetId = style.motionPackPhasePresetId,
                    )
                }
            }
        }

        if (isCustomCinematicTemplate(style.templateId)) {
            val preparedLine = ensureWordsForLine(line)
            val localMs = localUs / 1_000L
            val previousLines = collectPreviousLines(lines, localUs)
            val drawn = withUserTransform(canvas, style, widthPx, heightPx) {
                renderCustomTemplateLocked(
                    templateId = style.templateId,
                    canvas = canvas,
                    widthPx = widthPx,
                    heightPx = heightPx,
                    localMs = localMs,
                    beatGlow = beatGlow,
                    line = preparedLine,
                    style = style,
                    playbackSpeed = resolvedSpeed,
                    pacingMode = pacingMode,
                    previousLines = previousLines,
                )
            }
            if (drawn) return true
            return withUserTransform(canvas, style, widthPx, heightPx) {
                renderCustomIdleLocked(
                    templateId = style.templateId,
                    canvas = canvas,
                    widthPx = widthPx,
                    heightPx = heightPx,
                    localMs = localMs.coerceAtLeast(0L),
                    beatGlow = beatGlow,
                    previousLines = previousLines,
                    playbackSpeed = resolvedSpeed,
                    pacingMode = pacingMode,
                )
            }
        }

        val spec = KineticLyricTemplates.specFor(style.templateId)
        val face = resolveFileTypeface(style.customFontPath) ?: fontFaces[spec.font.ordinal]
        val primary = KineticLyricTemplates.resolvePrimaryArgb(spec, style)
        val accent = KineticLyricTemplates.resolveAccentArgb(spec, style)
        val upper = style.uppercase || spec.forceUppercase
        val lower = spec.forceLowercase && !upper
        val fontScale = (if (style.fontSizeScale.isFinite()) style.fontSizeScale else 1f).coerceIn(0.4f, 2.5f)
        val yFraction = (if (style.yFraction.isFinite()) style.yFraction else 0.78f).coerceIn(0.05f, 0.95f)

        val layout = findOrBuildLayout(
            line, spec, face, widthPx, heightPx, fontScale, yFraction, upper, lower, primary
        )
        if (layout.count == 0) return false

        // ---- Frame constants (tempo-locked to BPM, vocal density, and real line duration) ----
        fSpeed = resolvedSpeed
        fPacingMode = pacingMode
        fTempoScale = tempoScale
        fLineDurMs = max(120f, (line.endTimeUs - line.startTimeUs) / 1000f)
        fAnimRate = (1f / tempoScale).coerceIn(0.45f, 2.6f)
        val remainingMs = (line.endTimeUs - localUs) / 1000f
        fPosMs = (localUs / 1000f) * fSpeed
        fLocalUs = localUs
        fLineElapsedMs = (localUs - line.startTimeUs) / 1000f
        fExitFade = KineticMotion.exitFadeScaled(spec, remainingMs, fTempoScale, fLineDurMs)
        fExitDrift = KineticMotion.exitDriftScaled(spec, remainingMs, fTempoScale, fLineDurMs)
        if (fExitFade <= 0.003f) return false
        val lineRaw = KineticMotion.entranceRawScaled(spec, fLineElapsedMs, 0f, fTempoScale, fLineDurMs)
        fLineEntAlpha = KineticMotion.lerp(PAUSE_ALPHA_FLOOR, 1f, MotionCurves.smoothstep(lineRaw))
        fLineEntCurved = KineticMotion.entranceCurved(spec, lineRaw)
        fBeat = beatGlow
        fGain = danceGain
        fPrimary = primary
        fAccent = accent
        fGlow = if (spec.glowUsesAccent) accent else spec.glowArgb.toInt()
        fLocalScale = min(widthPx, heightPx) / 1080f

        // ---- Which word is speaking ----
        var activeIdx = -1
        var lastPast = -1
        for (i in 0 until layout.count) {
            if (localUs >= layout.endUs[i]) {
                lastPast = i
            } else if (localUs >= layout.startUs[i]) {
                activeIdx = i
            }
        }
        fActive = activeIdx
        fLastPast = lastPast

        fCrest = if (activeIdx >= 0) {
            val prev = max(0, activeIdx - 1).toFloat()
            val since = (localUs - layout.startUs[activeIdx]) / 1000f
            val activeDurMs = max(60f, (layout.endUs[activeIdx] - layout.startUs[activeIdx]) / 1000f)
            val crestMs = KineticMotion.adaptiveWordWindowMs(200f, fTempoScale, activeDurMs, 0.65f, 24f)
            prev + (activeIdx - prev) * MotionCurves.easeOutCubic(KineticMotion.clamp01(since / crestMs))
        } else if (lastPast >= 0) {
            lastPast.toFloat()
        } else {
            0f
        }

        fJitterDy = 0f
        if (spec.jitterPx > 0f && activeIdx >= 0) {
            val since = ((localUs - layout.startUs[activeIdx]) / 1000f) * fAnimRate
            val decay = 1f - MotionCurves.smoothstep(KineticMotion.clamp01(since / 140f))
            fJitterDy = min(spec.jitterPx, 1.45f) * fLocalScale * decay * sin(since * 0.35f)
        }

        configureTextPaints(spec, layout)

        // ---- Backdrops, then words ----
        val drewAnything = withUserTransform(canvas, style, widthPx, heightPx) {
            var drew = drawBlockBackdrop(canvas, layout, spec, style)
            if (spec.has(KineticFx.PILL)) drew = drawActivePill(canvas, layout, spec) || drew
            if (spec.has(KineticFx.MARKER)) drew = drawMarkers(canvas, layout, spec) || drew

            for (i in 0 until layout.count) {
                if (drawWord(canvas, layout, spec, i, false)) drew = true
            }
            if (spec.layoutMode != KineticLayoutMode.INLINE) {
                val heroIdx = if (activeIdx >= 0) activeIdx else if (lastPast >= 0) lastPast else 0
                if (drawWord(canvas, layout, spec, heroIdx, true)) drew = true
            }
            drew
        }

        resetPaints()
        return drewAnything
    }

    private fun resolveFileTypeface(path: String?): Typeface? {
        if (path.isNullOrBlank()) {
            cachedCustomFontPath = null
            cachedFileTypeface = null
            return null
        }
        if (path == cachedCustomFontPath) return cachedFileTypeface
        cachedCustomFontPath = path
        if ('\u0000' in path || path.split('/', '\\').any { it == ".." }) {
            cachedFileTypeface = null
            return null
        }
        cachedFileTypeface = runCatching {
            val file = File(path).canonicalFile
            val root = allowedFontsRoot?.canonicalFile?.path?.let { rootPath ->
                if (rootPath.endsWith(File.separator)) rootPath else "$rootPath${File.separator}"
            }
            val allowed = root == null || file.path.startsWith(root)
            if (allowed && file.isFile) Typeface.createFromFile(file) else null
        }.getOrNull()
        return cachedFileTypeface
    }

    private fun findOrBuildLayout(
        line: CaptionLine,
        spec: KineticTemplateSpec,
        face: Typeface,
        widthPx: Int,
        heightPx: Int,
        fontScale: Float,
        yFraction: Float,
        upper: Boolean,
        lower: Boolean,
        primary: Int
    ): LineLayout {
        val c1 = cachedLayoutPrimary
        if (c1 != null && c1.matches(line, widthPx, heightPx, fontScale, yFraction, upper, lower, spec.id, face, primary)) {
            return c1
        }
        val c2 = cachedLayoutSecondary
        if (c2 != null && c2.matches(line, widthPx, heightPx, fontScale, yFraction, upper, lower, spec.id, face, primary)) {
            return c2
        }
        val built = buildLayout(line, spec, face, widthPx, heightPx, fontScale, yFraction, upper, lower, primary)
        cachedLayoutSecondary = cachedLayoutPrimary
        cachedLayoutPrimary = built
        return built
    }

    private fun findLineIndex(lines: List<CaptionLine>, localUs: Long): Int {
        var lo = 0
        var hi = lines.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].startTimeUs <= localUs) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        var idx = found
        var steps = 0
        while (idx >= 0 && steps < 4) {
            if (lines[idx].endTimeUs > localUs) return idx
            idx--
            steps++
        }
        return -1
    }

    private fun configureTextPaints(spec: KineticTemplateSpec, layout: LineLayout) {
        val skew = spec.textSkewX - layout.feel.skew * fGain * 0.12f
        applyTextState(fillPaint, layout, spec.letterSpacingEm, skew)
        applyTextState(strokePaint, layout, spec.letterSpacingEm, skew)
        applyTextState(auxPaint, layout, spec.letterSpacingEm, skew)
        fillPaint.style = Paint.Style.FILL
        auxPaint.style = Paint.Style.FILL
    }

    private fun applyTextState(paint: Paint, layout: LineLayout, spacingEm: Float, skew: Float) {
        paint.typeface = layout.typeface
        paint.textSize = layout.sizePx
        paint.letterSpacing = spacingEm
        paint.textSkewX = skew
        paint.textAlign = Paint.Align.LEFT
    }

    private fun resetPaints() {
        fillPaint.shader = null
        fillPaint.clearShadowLayer()
        strokePaint.clearShadowLayer()
        auxPaint.clearShadowLayer()
        auxPaint.shader = null
        shapePaint.shader = null
    }

    // ------------------------------------------------------------------------------------
    // Layout (runs only when the line / frame size / style changes)
    // ------------------------------------------------------------------------------------

    private fun buildLayout(
        line: CaptionLine,
        spec: KineticTemplateSpec,
        face: Typeface,
        widthPx: Int,
        heightPx: Int,
        fontScale: Float,
        yFraction: Float,
        upper: Boolean,
        lower: Boolean,
        primary: Int
    ): LineLayout {
        val usable = line.words.filter { it.text.isNotBlank() }
        val synth = if (usable.isEmpty()) {
            KineticMotion.synthesizeWords(line.text, line.startTimeUs, line.endTimeUs)
        } else {
            null
        }
        val n = synth?.texts?.size ?: usable.size

        val texts = Array(n) { idx ->
            val source = synth?.texts?.get(idx) ?: usable[idx].text.trim()
            convertCase(source, upper, lower)
        }
        val starts = LongArray(n) { idx -> synth?.startUs?.get(idx) ?: usable[idx].startUs }
        val ends = LongArray(n) { idx ->
            val e = synth?.endUs?.get(idx) ?: usable[idx].endUs
            max(e, starts[idx] + 1000L)
        }

        val mode = spec.layoutMode
        val rowScale = if (mode == KineticLayoutMode.INLINE) 1f else spec.leadScale
        val maxW = KineticMotion.safeTextWidthPx(widthPx)
        var sizePx = min(widthPx, heightPx) * spec.sizeFraction * fontScale

        val widths = FloatArray(n)
        val rows = IntArray(n)
        var rowCount = if (n > 0) 1 else 0
        var spaceW = 0f
        var attempt = 0
        while (true) {
            fillPaint.typeface = face
            fillPaint.textSize = sizePx
            fillPaint.letterSpacing = spec.letterSpacingEm
            fillPaint.textSkewX = spec.textSkewX
            var widest = 0f
            for (k in 0 until n) {
                widths[k] = fillPaint.measureText(texts[k])
                widest = max(widest, widths[k] * rowScale)
            }
            spaceW = computeWordSpaceWidthPx(
                measuredSpacePx = fillPaint.measureText(" "),
                textSizePx = sizePx,
                textSkewX = spec.textSkewX,
                activePop = spec.activePop,
                isCondensed = spec.font == KineticFont.CONDENSED_BOLD,
            )
            if (widest > maxW && attempt < 8 && sizePx > MIN_WRAP_TEXT_PX) {
                sizePx = max(MIN_WRAP_TEXT_PX, sizePx * (maxW / widest) * 0.985f)
                attempt++
                continue
            }
            rowCount = KineticMotion.assignRows(widths, n, rowScale, spaceW, maxW, rows)
            if (rowCount > KineticMotion.MAX_ROWS && attempt < 8 && sizePx > MIN_WRAP_TEXT_PX) {
                sizePx = max(MIN_WRAP_TEXT_PX, sizePx * 0.88f)
                attempt++
                continue
            }
            break
        }
        fillPaint.textSkewX = 0f

        fillPaint.getFontMetrics(fontMetrics)
        val ascent = fontMetrics.ascent
        val descent = fontMetrics.descent
        val rowH = (descent - ascent) * 1.06f

        val heroMax = FloatArray(n) { k -> (maxW * 0.98f) / max(1f, widths[k]) }

        val gap = sizePx * 0.20f
        val heroSpecScale = spec.heroScale
        val totalH = if (mode == KineticLayoutMode.INLINE) {
            rowH * rowCount
        } else {
            rowH * rowScale * rowCount + gap + rowH * heroSpecScale
        }
        val minTop = heightPx * 0.04f
        val maxTop = heightPx * 0.96f - totalH
        val desiredTop = heightPx * yFraction - totalH * 0.5f
        val top = if (maxTop < minTop) minTop else desiredTop.coerceIn(minTop, maxTop)

        val leadTop = if (mode == KineticLayoutMode.HERO_ABOVE) top + rowH * heroSpecScale + gap else top
        val rowBaseline = FloatArray(max(rowCount, 1)) { r -> leadTop + r * rowH * rowScale - ascent * rowScale }
        val heroBaseline = when (mode) {
            KineticLayoutMode.INLINE -> 0f
            KineticLayoutMode.HERO_BELOW -> top + rowH * rowScale * rowCount + gap - ascent * heroSpecScale
            KineticLayoutMode.HERO_ABOVE -> top - ascent * heroSpecScale
        }

        val x = FloatArray(n)
        var blockLeft = widthPx.toFloat()
        var blockRight = 0f
        var cursorIndex = 0
        for (r in 0 until rowCount) {
            var rowW = 0f
            var s = cursorIndex
            while (s < n && rows[s] == r) {
                if (s > cursorIndex) rowW += spaceW * rowScale
                rowW += widths[s] * rowScale
                s++
            }
            val left = (widthPx - rowW) / 2f
            var pen = left
            var t = cursorIndex
            while (t < n && rows[t] == r) {
                x[t] = pen
                pen += widths[t] * rowScale + spaceW * rowScale
                t++
            }
            blockLeft = min(blockLeft, left)
            blockRight = max(blockRight, left + rowW)
            cursorIndex = s
        }
        if (n == 0) {
            blockLeft = 0f
            blockRight = 0f
        }

        val blockTop = if (mode == KineticLayoutMode.INLINE) leadTop else top
        val blockBottom = if (mode == KineticLayoutMode.INLINE) leadTop + rowH * rowScale * rowCount else top + totalH

        val gradient: Shader? = if (spec.has(KineticFx.GRADIENT_FILL)) {
            chromeGradient(primary, sizePx)
        } else {
            null
        }
        val glassShader: Shader? = if (spec.has(KineticFx.GLASS)) {
            LinearGradient(
                0f, blockTop, 0f, blockBottom + sizePx * 0.3f,
                intArrayOf(0x38FFFFFF, 0x05FFFFFF), null, Shader.TileMode.CLAMP
            )
        } else {
            null
        }

        return LineLayout(
            line = line,
            widthPx = widthPx,
            heightPx = heightPx,
            fontScale = fontScale,
            yFraction = yFraction,
            upper = upper,
            lower = lower,
            templateId = spec.id,
            typeface = face,
            primaryArgb = primary,
            count = n,
            texts = texts,
            startUs = starts,
            endUs = ends,
            x = x,
            w = widths,
            row = rows,
            heroMaxScale = heroMax,
            sizePx = sizePx,
            rowScale = rowScale,
            rowCount = rowCount,
            rowBaseline = rowBaseline,
            heroBaseline = heroBaseline,
            ascent = ascent,
            descent = descent,
            blockLeft = blockLeft,
            blockTop = blockTop,
            blockRight = blockRight,
            blockBottom = blockBottom,
            feel = resolveFeel(line.text),
            gradient = gradient,
            glassShader = glassShader
        )
    }

    private fun convertCase(text: String, upper: Boolean, lower: Boolean): String =
        if (upper) text.uppercase(Locale.ROOT) else if (lower) text.lowercase(Locale.ROOT) else text

    private fun chromeGradient(primary: Int, sizePx: Float): Shader {
        val top = KineticMotion.lerpColor(primary, ARGB_WHITE, 0.55f)
        val band = KineticMotion.lerpColor(primary, 0xFF2B3544.toInt(), 0.55f)
        val low = KineticMotion.lerpColor(primary, ARGB_WHITE, 0.35f)
        return LinearGradient(
            0f, -sizePx * 0.74f, 0f, sizePx * 0.10f,
            intArrayOf(top, primary, band, low),
            floatArrayOf(0f, 0.46f, 0.56f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    // ------------------------------------------------------------------------------------
    // Line-level backdrops
    // ------------------------------------------------------------------------------------

    private fun drawBlockBackdrop(canvas: Canvas, layout: LineLayout, spec: KineticTemplateSpec, style: CaptionStyle): Boolean {
        val glass = spec.has(KineticFx.GLASS)
        val alpha255 = if (glass) {
            if (style.backgroundAlpha > 0f) style.backgroundAlpha * 255f else GLASS_DEFAULT_ALPHA_255
        } else {
            style.backgroundAlpha * 255f
        }
        if (alpha255 <= 0.5f) return false
        val lineAlpha = fLineEntAlpha * fExitFade
        if (lineAlpha <= 0.01f) return false

        val padX = layout.sizePx * 0.55f
        val padY = layout.sizePx * 0.28f
        val lineEnt = 1f - fLineEntCurved
        val lineDx = spec.entranceDxFrac * layout.sizePx * lineEnt + spec.exitDxFrac * layout.sizePx * fExitDrift
        val lineDy = spec.entranceDyFrac * layout.sizePx * lineEnt - spec.exitDriftFrac * layout.sizePx * fExitDrift
        rectA.set(
            layout.blockLeft - padX + lineDx,
            layout.blockTop - padY + lineDy,
            layout.blockRight + padX + lineDx,
            layout.blockBottom + padY + lineDy
        )
        val radius = min(rectA.height() * 0.5f, layout.sizePx * 0.9f)
        val pop = KineticMotion.lerp(0.94f, 1f, fLineEntCurved)

        canvas.save()
        canvas.scale(pop, pop, rectA.centerX(), rectA.centerY())

        shapePaint.shader = null
        shapePaint.color = KineticMotion.withAlpha(ARGB_PANEL, (alpha255 / 255f) * lineAlpha)
        canvas.drawRoundRect(rectA, radius, radius, shapePaint)

        if (glass) {
            shapePaint.shader = layout.glassShader
            shapePaint.color = KineticMotion.withAlpha(ARGB_WHITE, lineAlpha)
            canvas.drawRoundRect(rectA, radius, radius, shapePaint)
            shapePaint.shader = null

            val stroke = max(1f, fLocalScale)
            borderPaint.strokeWidth = stroke
            borderPaint.color = KineticMotion.withAlpha(ARGB_WHITE, 0.38f * lineAlpha)
            rectB.set(rectA.left + stroke * 0.5f, rectA.top + stroke * 0.5f, rectA.right - stroke * 0.5f, rectA.bottom - stroke * 0.5f)
            canvas.drawRoundRect(rectB, radius, radius, borderPaint)
        }
        canvas.restore()
        return true
    }

    private fun wordPillRect(layout: LineLayout, idx: Int, out: RectF) {
        val rs = layout.rowScale
        val baseline = layout.rowBaseline[layout.row[idx]]
        val padX = layout.sizePx * 0.24f * rs
        out.set(
            layout.x[idx] - padX,
            baseline + layout.ascent * rs * 0.88f,
            layout.x[idx] + layout.w[idx] * rs + padX,
            baseline + layout.descent * rs
        )
    }

    /** Computes the per-word (dx, dy) offset into [scratchDx]/[scratchDy] so pills/markers track moving words. */
    private fun computeWordOffset(
        layout: LineLayout,
        spec: KineticTemplateSpec,
        i: Int,
        hero: Boolean,
        ent: Float,
        activeMix: Float
    ) {
        val size = layout.sizePx
        var dx = spec.entranceDxFrac * size * ent + spec.exitDxFrac * size * fExitDrift
        var dy = spec.entranceDyFrac * size * ent - spec.exitDriftFrac * size * fExitDrift
        if (!hero && spec.activeLiftFrac > 0f) {
            dy -= spec.activeLiftFrac * size * activeMix
        }
        val beatAmt = fBeat * fGain
        dy -= beatAmt * spec.beatLiftFrac * size * (0.35f + 0.65f * activeMix)
        dx += sin(fPosMs * 0.0058f + i * 0.9f) * spec.beatSwayFrac * size * fGain * (0.35f + fBeat)
        dy -= sin(fPosMs * 0.0031f + i * 0.7f) * layout.feel.buoyancy * size * 0.045f * fGain
        if (!hero && spec.has(KineticFx.WAVE)) {
            val amp = size * spec.waveAmpFrac * (0.55f + 0.9f * fBeat * fGain)
            dy += -amp * cos((i - fCrest) * 0.85f) + amp * 0.18f * sin(fPosMs * 0.0062f + i * 0.9f)
        }
        if (!hero && spec.has(KineticFx.SINE_FLOAT)) {
            dy += sin(fPosMs * 0.0021f + i * 0.6f) * size * 0.04f
        }
        dy += fJitterDy
        scratchDx = dx
        scratchDy = dy
    }

    /** KINETIC_POP: a vibrant accent pill that slides from the previous word to the active one. */
    private fun drawActivePill(canvas: Canvas, layout: LineLayout, spec: KineticTemplateSpec): Boolean {
        val idx = if (fActive >= 0) fActive else fLastPast
        if (idx < 0) return false
        val sinceStartMs = (fLocalUs - layout.startUs[idx]) / 1000f
        val sinceEndMs = (fLocalUs - layout.endUs[idx]) / 1000f
        val durMs = max(60f, (layout.endUs[idx] - layout.startUs[idx]) / 1000f)
        val pillFadeMs = KineticMotion.adaptiveWordWindowMs(160f, fTempoScale, durMs, 0.70f, 24f)
        var alpha = fLineEntAlpha * fExitFade
        if (sinceEndMs > 0f) {
            alpha *= 1f - MotionCurves.smoothstep(KineticMotion.clamp01(sinceEndMs / pillFadeMs))
        }
        if (alpha <= 0.01f) return false

        wordPillRect(layout, idx, rectB)
        val pillPopMs = KineticMotion.adaptiveWordWindowMs(170f, fTempoScale, durMs, 0.60f, 20f)
        val pillSlideMs = KineticMotion.adaptiveWordWindowMs(190f, fTempoScale, durMs, 0.65f, 20f)
        val pop = MotionCurves.easeOutBack(KineticMotion.clamp01(sinceStartMs / pillPopMs))
        if (idx > 0 && sinceStartMs < pillSlideMs * 1.35f) {
            wordPillRect(layout, idx - 1, rectC)
            val t = MotionCurves.easeOutCubic(KineticMotion.clamp01(sinceStartMs / pillSlideMs))
            rectA.set(
                KineticMotion.lerp(rectC.left, rectB.left, t),
                KineticMotion.lerp(rectC.top, rectB.top, t),
                KineticMotion.lerp(rectC.right, rectB.right, t),
                KineticMotion.lerp(rectC.bottom, rectB.bottom, t)
            )
        } else {
            val k = 0.72f + 0.28f * pop
            val halfW = rectB.width() * 0.5f * k
            val halfH = rectB.height() * 0.5f * k
            rectA.set(rectB.centerX() - halfW, rectB.centerY() - halfH, rectB.centerX() + halfW, rectB.centerY() + halfH)
        }
        val delay = KineticMotion.staggerDelayMs(spec, idx, layout.count, fTempoScale, fLineDurMs)
        val raw = KineticMotion.entranceRawScaled(spec, fLineElapsedMs, delay, fTempoScale, fLineDurMs)
        val ent = 1f - KineticMotion.entranceCurved(spec, raw)
        val activeInMs = KineticMotion.adaptiveWordWindowMs(120f, fTempoScale, durMs, 0.55f, 18f)
        val activeOutMs = KineticMotion.adaptiveWordWindowMs(220f, fTempoScale, durMs, 0.80f, 24f)
        val activeMix = if (sinceEndMs < 0f) {
            MotionCurves.smoothstep(KineticMotion.clamp01(sinceStartMs / activeInMs))
        } else {
            1f - MotionCurves.smoothstep(KineticMotion.clamp01(sinceEndMs / activeOutMs))
        }
        computeWordOffset(layout, spec, idx, false, ent, activeMix)
        rectA.offset(scratchDx, scratchDy)

        shapePaint.shader = null
        shapePaint.color = KineticMotion.withAlpha(fAccent, alpha * 0.96f)
        val radius = rectA.height() * 0.5f
        canvas.drawRoundRect(rectA, radius, radius, shapePaint)
        return true
    }

    /** HIGHLIGHT_MARKER: brush stroke with rounded caps sweeping behind each word as it is spoken. */
    private fun drawMarkers(canvas: Canvas, layout: LineLayout, spec: KineticTemplateSpec): Boolean {
        val rs = layout.rowScale
        var drew = false
        for (i in 0 until layout.count) {
            val sinceStartMs = (fLocalUs - layout.startUs[i]) / 1000f
            val sinceEndMs = (fLocalUs - layout.endUs[i]) / 1000f
            val durMs = max(60f, (layout.endUs[i] - layout.startUs[i]) / 1000f)
            val markerOutMs = KineticMotion.adaptiveWordWindowMs(180f, fTempoScale, durMs, 0.75f, 24f)
            if (sinceStartMs < 0f || sinceEndMs > markerOutMs) continue

            val sweepMs = (durMs * 0.92f).coerceAtLeast(60f)
            val sweep = MotionCurves.smoothstep(KineticMotion.clamp01(sinceStartMs / sweepMs))
            var alpha = fLineEntAlpha * fExitFade
            if (sinceEndMs > 0f) {
                alpha *= 1f - MotionCurves.smoothstep(KineticMotion.clamp01(sinceEndMs / markerOutMs))
            }
            if (alpha <= 0.01f || sweep <= 0.001f) continue

            val baseline = layout.rowBaseline[layout.row[i]]
            val padX = layout.sizePx * 0.14f * rs
            val left = layout.x[i] - padX
            val fullW = layout.w[i] * rs + 2f * padX
            rectA.set(
                left,
                baseline - layout.sizePx * 0.66f * rs,
                left + fullW * sweep,
                baseline + layout.sizePx * 0.12f * rs
            )
            val delay = KineticMotion.staggerDelayMs(spec, i, layout.count, fTempoScale, fLineDurMs)
            val raw = KineticMotion.entranceRawScaled(spec, fLineElapsedMs, delay, fTempoScale, fLineDurMs)
            val ent = 1f - KineticMotion.entranceCurved(spec, raw)
            val activeInMs = KineticMotion.adaptiveWordWindowMs(120f, fTempoScale, durMs, 0.55f, 18f)
            val activeOutMs = KineticMotion.adaptiveWordWindowMs(220f, fTempoScale, durMs, 0.80f, 24f)
            val activeMix = if (sinceEndMs < 0f) {
                MotionCurves.smoothstep(KineticMotion.clamp01(sinceStartMs / activeInMs))
            } else {
                1f - MotionCurves.smoothstep(KineticMotion.clamp01(sinceEndMs / activeOutMs))
            }
            computeWordOffset(layout, spec, i, false, ent, activeMix)
            rectA.offset(scratchDx, scratchDy)

            val radius = rectA.height() * 0.5f
            shapePaint.shader = null
            shapePaint.color = KineticMotion.withAlpha(fAccent, alpha * 0.88f)
            canvas.drawRoundRect(rectA, radius, radius, shapePaint)
            drew = true
        }
        return drew
    }

    // ------------------------------------------------------------------------------------
    // Word drawing
    // ------------------------------------------------------------------------------------

    private fun drawGlyphs(canvas: Canvas, text: String, count: Int, x: Float, y: Float, paint: Paint) {
        var n = min(count, text.length)
        if (n <= 0) return
        if (n < text.length && Character.isHighSurrogate(text[n - 1])) n++
        canvas.drawText(text, 0, n, x, y, paint)
    }

    private fun drawWord(canvas: Canvas, layout: LineLayout, spec: KineticTemplateSpec, i: Int, hero: Boolean): Boolean {
        val size = layout.sizePx
        val sinceStartMs = (fLocalUs - layout.startUs[i]) / 1000f
        val sinceEndMs = (fLocalUs - layout.endUs[i]) / 1000f
        val upcoming = sinceStartMs < 0f
        val active = !upcoming && sinceEndMs < 0f
        val past = sinceEndMs >= 0f
        val typewriter = spec.has(KineticFx.TYPEWRITER)
        if (upcoming && typewriter && !hero) return false

        val twoTier = spec.layoutMode != KineticLayoutMode.INLINE
        val durMs = max(1f, (layout.endUs[i] - layout.startUs[i]) / 1000f)
        val wordProgress = if (upcoming) 0f else if (past) 1f else KineticMotion.clamp01(sinceStartMs / durMs)
        val rs = if (hero) 1f else layout.rowScale
        val wPx = layout.w[i]

        // ---- Entrance (staggered, curved, tempo-locked to BPM & line duration) ----
        val delay = if (hero) 0f else KineticMotion.staggerDelayMs(spec, i, layout.count, fTempoScale, fLineDurMs)
        val raw = KineticMotion.entranceRawScaled(spec, fLineElapsedMs, delay, fTempoScale, fLineDurMs)
        val ep = KineticMotion.entranceCurved(spec, raw)
        val ent = 1f - ep

        var cx = if (hero) layout.widthF * 0.5f else layout.x[i] + wPx * rs * 0.5f
        val baseY = if (hero) layout.heroBaseline else layout.rowBaseline[layout.row[i]]
        if (!hero && spec.entranceSpread != 0f) {
            cx += (cx - layout.widthF * 0.5f) * spec.entranceSpread * ent
        }

        // ---- Active / settled mix (scaled to real word duration & song tempo) ----
        val animSinceStartMs = sinceStartMs * fAnimRate
        val activeInMs = KineticMotion.adaptiveWordWindowMs(120f, fTempoScale, durMs, 0.55f, 18f)
        val activeOutMs = KineticMotion.adaptiveWordWindowMs(220f, fTempoScale, durMs, 0.80f, 24f)
        val activeMix = if (upcoming) {
            0f
        } else if (active) {
            MotionCurves.smoothstep(KineticMotion.clamp01(sinceStartMs / activeInMs))
        } else {
            1f - MotionCurves.smoothstep(KineticMotion.clamp01(sinceEndMs / activeOutMs))
        }

        // ---- Scale and alpha ----
        var alphaState = KineticMotion.stateAlphaScaled(spec, sinceStartMs, sinceEndMs, fTempoScale, durMs)
        var scale: Float
        if (hero) {
            val heroBase = min(spec.heroScale, layout.heroMaxScale[i])
            val heroPopMs = KineticMotion.adaptiveWordWindowMs(HERO_POP_MS, fTempoScale, durMs, 0.60f, 24f)
            val pop = MotionCurves.easeOutBack(KineticMotion.clamp01(sinceStartMs / heroPopMs))
            scale = heroBase * (0.86f + 0.14f * pop)
            if (active) {
                val heroInMs = KineticMotion.adaptiveWordWindowMs(110f, fTempoScale, durMs, 0.50f, 18f)
                alphaState *= KineticMotion.lerp(0.35f, 1f, MotionCurves.smoothstep(KineticMotion.clamp01(sinceStartMs / heroInMs)))
            }
        } else {
            scale = rs *
                KineticMotion.activeScaleScaled(spec, sinceStartMs, sinceEndMs, fTempoScale, durMs) *
                KineticMotion.lerp(spec.entranceScaleFrom, 1f, ep)
        }
        var alpha = alphaState * fExitFade
        val wordEntAlpha = if (hero) {
            fLineEntAlpha
        } else if (i == 0 || active || past) {
            KineticMotion.lerp(PAUSE_ALPHA_FLOOR, 1f, MotionCurves.smoothstep(raw))
        } else {
            MotionCurves.smoothstep(raw)
        }
        alpha *= wordEntAlpha
        if (twoTier && !hero) alpha *= spec.leadDim
        if (spec.has(KineticFx.NEON_FLICKER) && raw < 1f) {
            val flicker = 0.5f + 0.5f * sin(raw * 47f + i * 1.7f)
            alpha *= 0.45f + 0.55f * flicker
        }
        val wAlpha = alpha.coerceIn(0f, 1f)
        if (wAlpha <= 0.004f) return false

        // ---- Position offsets ----
        val beatAmt = fBeat * fGain
        computeWordOffset(layout, spec, i, hero, ent, activeMix)
        val dx = scratchDx
        val dy = scratchDy
        val pacingPopBoost = when (fPacingMode) {
            LyricsPacingMode.MELODIC -> 0.00f
            LyricsPacingMode.SPEECH -> 0.03f * activeMix
            LyricsPacingMode.FAST -> 0.11f * activeMix
        }
        scale *= 1f + pacingPopBoost + layout.feel.thump * fBeat * 0.05f * fGain * (0.4f + 0.6f * activeMix)

        var rot = 0f
        if (!hero && spec.has(KineticFx.ALT_TILT)) {
            rot = (if (i % 2 == 0) -spec.tiltDeg else spec.tiltDeg) * MotionCurves.smoothstep(raw)
        }

        // ---- Colours ----
        var fillColor = fPrimary
        when (spec.activeFill) {
            KineticActiveFill.ACCENT -> fillColor = KineticMotion.lerpColor(fPrimary, fAccent, activeMix)
            KineticActiveFill.BRIGHT -> fillColor = KineticMotion.lerpColor(fPrimary, ARGB_WHITE, activeMix * 0.4f)
            KineticActiveFill.KEEP_PRIMARY -> Unit
        }
        val activeText = spec.activeTextArgb
        if (activeText != null) {
            fillColor = KineticMotion.lerpColor(fillColor, activeText.toInt(), activeMix)
        }

        val text = layout.texts[i]
        val len = text.length
        var shown = if (typewriter) {
            if (past) len else min(len, ceil(len * KineticMotion.typeReveal(wordProgress)).toInt())
        } else {
            len
        }
        if (shown in 1 until len && Character.isHighSurrogate(text[shown - 1])) {
            shown++
        }

        // ---- Transform: pivot at mid x-height so pops and tilts feel centred ----
        val pivotY = -size * 0.30f
        canvas.save()
        canvas.translate(cx + dx, baseY + dy)
        if (rot != 0f) canvas.rotate(rot, 0f, pivotY)
        canvas.scale(scale, scale, 0f, pivotY)
        val tx = -wPx * 0.5f

        val isNeon = spec.has(KineticFx.DUAL_NEON)
        val hollow = spec.has(KineticFx.HOLLOW)

        // 1. Motion echo (chrome): ghost trail while sliding in / right after word onset
        if (spec.has(KineticFx.MOTION_ECHO)) {
            val onset = if (active) 1f - MotionCurves.smoothstep(KineticMotion.clamp01(animSinceStartMs / 170f)) else 0f
            val echoP = max(ent, onset)
            if (echoP > 0.02f) {
                auxPaint.shader = null
                for (k in 1..2) {
                    auxPaint.color = KineticMotion.withAlpha(fillColor, wAlpha * echoP * (0.30f / k))
                    drawGlyphs(canvas, text, shown, tx - k * size * 0.30f * echoP, 0f, auxPaint)
                }
            }
        }

        // 2. Hard offset shadow (street poster look)
        if (spec.has(KineticFx.HARD_SHADOW)) {
            val sdx = spec.shadowDxFrac * size
            val sdy = spec.shadowDyFrac * size
            val shadowColor = KineticMotion.withAlpha(spec.shadowArgb.toInt(), wAlpha * spec.shadowAlpha)
            if (spec.strokeWidthFrac > 0f) {
                strokePaint.strokeWidth = size * spec.strokeWidthFrac
                strokePaint.color = shadowColor
                drawGlyphs(canvas, text, shown, tx + sdx, sdy, strokePaint)
            }
            auxPaint.shader = null
            auxPaint.color = shadowColor
            drawGlyphs(canvas, text, shown, tx + sdx, sdy, auxPaint)
        }

        // 3. Glow / neon bloom (radii clamped to 25px for HWUI/software-export parity)
        if (isNeon) {
            val bloom = spec.glowRadiusFrac * size *
                (0.7f + 0.9f * fBeat * fGain * spec.beatGlowGain + 0.4f * activeMix)
            val tube = size * spec.strokeWidthFrac
            strokePaint.strokeWidth = tube * 0.5f
            strokePaint.color = KineticMotion.withAlpha(fGlow, wAlpha * 0.55f)
            strokePaint.setShadowLayer(clampShadowRadius(bloom * 1.9f), 0f, 0f, KineticMotion.withAlpha(fGlow, wAlpha * 0.6f))
            drawGlyphs(canvas, text, shown, tx, 0f, strokePaint)
            strokePaint.strokeWidth = tube
            strokePaint.color = KineticMotion.withAlpha(fGlow, wAlpha * 0.95f)
            strokePaint.setShadowLayer(clampShadowRadius(bloom), 0f, 0f, KineticMotion.withAlpha(fGlow, wAlpha))
            drawGlyphs(canvas, text, shown, tx, 0f, strokePaint)
            strokePaint.clearShadowLayer()
        } else if (spec.glowRadiusFrac > 0f || layout.feel.halo > 0f) {
            var radius = spec.glowRadiusFrac * size * (1f + spec.beatGlowGain * fBeat * fGain * 0.7f)
            var glowA = spec.glowAlpha *
                (KineticMotion.INACTIVE_GLOW_FACTOR + (1f - KineticMotion.INACTIVE_GLOW_FACTOR) * activeMix)
            if (spec.has(KineticFx.HEADLIGHT)) {
                val burst = if (active) 1f - MotionCurves.smoothstep(KineticMotion.clamp01(animSinceStartMs / 340f)) else 0f
                radius *= 1f + activeMix * (1.1f * (0.55f + 0.45f * burst) + 0.35f * fBeat * fGain)
                glowA += 0.25f * burst
            }
            glowA = min(1f, glowA + layout.feel.halo * 0.22f * fGain)
            if (fGain > 0f) {
                radius = max(radius, size * 0.12f * layout.feel.halo)
            }
            if (radius >= 1f && glowA > 0.01f) {
                val clampedRadius = clampShadowRadius(radius)
                if (hollow) {
                    strokePaint.strokeWidth = size * spec.strokeWidthFrac
                    strokePaint.color = KineticMotion.withAlpha(fGlow, wAlpha * glowA * 0.6f)
                    strokePaint.setShadowLayer(clampedRadius, 0f, 0f, KineticMotion.withAlpha(fGlow, wAlpha * glowA))
                    drawGlyphs(canvas, text, shown, tx, 0f, strokePaint)
                    strokePaint.clearShadowLayer()
                } else {
                    auxPaint.shader = null
                    auxPaint.color = KineticMotion.withAlpha(fGlow, wAlpha * glowA * 0.55f)
                    auxPaint.setShadowLayer(clampedRadius, 0f, 0f, KineticMotion.withAlpha(fGlow, wAlpha * glowA))
                    drawGlyphs(canvas, text, shown, tx, 0f, auxPaint)
                    auxPaint.clearShadowLayer()
                }
            }
        }

        // 4. Outline stroke (not for neon tube or hollow, which stroke on their own)
        if (spec.strokeWidthFrac > 0f && !isNeon && !hollow) {
            strokePaint.strokeWidth = size * spec.strokeWidthFrac
            strokePaint.color = KineticMotion.withAlpha(spec.strokeArgb.toInt(), wAlpha)
            drawGlyphs(canvas, text, shown, tx, 0f, strokePaint)
        }

        // 5. RGB split echo on onset and strong beats, then a sharp lock
        if (spec.has(KineticFx.RGB_SPLIT) && active) {
            val onset = 1f - KineticMotion.clamp01(animSinceStartMs / 90f)
            val beatK = KineticMotion.clamp01((beatAmt - 0.72f) / 0.28f)
            val split = max(onset, beatK * 0.7f)
            if (split > 0.02f) {
                val off = size * 0.07f * split
                auxPaint.shader = null
                auxPaint.color = KineticMotion.withAlpha(ARGB_CYAN, wAlpha * 0.75f)
                drawGlyphs(canvas, text, shown, tx - off, -off * 0.12f, auxPaint)
                auxPaint.color = KineticMotion.withAlpha(ARGB_MAGENTA, wAlpha * 0.75f)
                drawGlyphs(canvas, text, shown, tx + off, off * 0.12f, auxPaint)
            }
        }

        // 6. Main fill
        if (spec.shadowAlpha > 0f && spec.shadowBlurFrac > 0f && !spec.has(KineticFx.HARD_SHADOW) && !hollow) {
            fillPaint.setShadowLayer(
                clampShadowRadius(spec.shadowBlurFrac * size),
                spec.shadowDxFrac * size,
                spec.shadowDyFrac * size,
                KineticMotion.withAlpha(spec.shadowArgb.toInt(), wAlpha * spec.shadowAlpha)
            )
        }

        if (hollow) {
            val outline = KineticMotion.lerpColor(fPrimary, fAccent, activeMix)
            strokePaint.strokeWidth = size * spec.strokeWidthFrac
            strokePaint.color = KineticMotion.withAlpha(outline, wAlpha)
            drawGlyphs(canvas, text, shown, tx, 0f, strokePaint)
            if (activeMix > 0.01f) {
                val pop = MotionCurves.lyricPopIn(KineticMotion.clamp01(animSinceStartMs / 200f))
                val fillA = wAlpha * activeMix * (if (pop.isNaN()) 1f else pop.coerceIn(0f, 1f))
                fillPaint.color = KineticMotion.withAlpha(fAccent, fillA)
                drawGlyphs(canvas, text, shown, tx, 0f, fillPaint)
            }
        } else if (spec.has(KineticFx.SWEEP)) {
            if (past || wordProgress >= 0.999f) {
                fillPaint.color = KineticMotion.withAlpha(fAccent, wAlpha)
                drawGlyphs(canvas, text, shown, tx, 0f, fillPaint)
            } else {
                fillPaint.color = KineticMotion.withAlpha(fPrimary, wAlpha)
                drawGlyphs(canvas, text, shown, tx, 0f, fillPaint)
                fillPaint.clearShadowLayer()
                if (wordProgress > 0f) {
                    canvas.save()
                    canvas.clipRect(tx, layout.ascent - size * 0.25f, tx + wPx * wordProgress, layout.descent + size * 0.25f)
                    fillPaint.color = KineticMotion.withAlpha(fAccent, wAlpha)
                    drawGlyphs(canvas, text, shown, tx, 0f, fillPaint)
                    canvas.restore()
                }
            }
        } else if (isNeon) {
            fillPaint.color = KineticMotion.withAlpha(KineticMotion.lerpColor(fPrimary, fGlow, 0.35f), wAlpha)
            drawGlyphs(canvas, text, shown, tx, 0f, fillPaint)
            fillPaint.clearShadowLayer()
            strokePaint.strokeWidth = max(1f, size * 0.012f)
            strokePaint.color = KineticMotion.withAlpha(ARGB_WHITE, wAlpha * 0.9f)
            drawGlyphs(canvas, text, shown, tx, 0f, strokePaint)
        } else {
            if (spec.has(KineticFx.GRADIENT_FILL)) {
                fillPaint.shader = layout.gradient
                fillPaint.color = KineticMotion.withAlpha(ARGB_WHITE, wAlpha)
            } else {
                fillPaint.shader = null
                fillPaint.color = KineticMotion.withAlpha(fillColor, wAlpha)
            }
            drawGlyphs(canvas, text, shown, tx, 0f, fillPaint)
            fillPaint.shader = null
        }
        fillPaint.clearShadowLayer()

        // 7. Typewriter cursor bar at the active tip
        if (typewriter && !hero) {
            val host = if (fActive >= 0) i == fActive else i == fLastPast
            val blinkOn = ((fPosMs / 530f).toInt() and 1) == 0
            if (host && blinkOn) {
                val revealedW = if (shown <= 0) 0f else fillPaint.measureText(text, 0, min(shown, len))
                val left = tx + revealedW + size * 0.04f
                shapePaint.shader = null
                shapePaint.color = KineticMotion.withAlpha(fAccent, wAlpha)
                canvas.drawRect(left, layout.ascent * 0.82f, left + size * 0.085f, layout.descent * 0.5f, shapePaint)
            }
        }

        canvas.restore()
        return true
    }

    private fun clampShadowRadius(radiusPx: Float): Float = radiusPx.coerceIn(1f, MAX_SHADOW_BLUR_PX)

    // ------------------------------------------------------------------------------------
    // Metaphor + dance adapters
    //
    // Typed adapters over :core:model LyricMetaphorAnalyzer & LyricDanceSettings.
    // ------------------------------------------------------------------------------------

    private fun resolveDanceGain(settings: LyricDanceSettings): Float {
        if (!settings.autoDanceEnabled) return 0f
        return settings.intensity.scale.coerceIn(0f, 1.5f)
    }

    private fun resolveFeel(text: String): MetaphorFeel {
        if (!danceSettings.metaphorFxEnabled) return MetaphorFeel(0f, 0f, 0f, 0f)
        val match = LyricMetaphorAnalyzer.analyzeLine(text, settings = danceSettings)
        val upper = text.uppercase(Locale.ROOT)
        val speed = match.motif == LyricMotif.BREAK_GLITCH ||
            containsAny(upper, "SPEED", "FAST", "RACE", "ROAD", "RIDE", "DRIVE", "HIGHWAY", "WIND", "RUSH")
        val buoyant = match.motif == LyricMotif.SKY_FLOAT || match.motif == LyricMotif.FADE_GHOST ||
            containsAny(upper, "FLOAT", "SKY", "CLOUD", "DREAM", "WING", "SOAR", "DRIFT", "OCEAN", "FLY")
        val thump = match.motif == LyricMotif.HEART_PULSE || match.motif == LyricMotif.GRAVITY_FALL ||
            containsAny(upper, "BASS", "DRUM", "THUNDER", "HEART", "BEAT", "POUND", "BOOM", "PULSE", "STOMP")
        val warm = match.motif == LyricMotif.FIRE_HEAT || match.motif == LyricMotif.WATER_RAIN ||
            containsAny(upper, "WARM", "SUN", "LIGHT", "LOVE", "GOLD", "FIRE", "GLOW", "SHINE", "STAR", "FLAME")
        return MetaphorFeel(
            skew = if (speed) 1f else 0f,
            buoyancy = if (buoyant) 1f else 0f,
            thump = if (thump) 1f else 0f,
            halo = if (warm) 1f else 0f
        )
    }

    private fun containsAny(haystack: String, vararg needles: String): Boolean {
        for (needle in needles) {
            if (haystack.contains(needle)) return true
        }
        return false
    }

    private fun isCustomCinematicTemplate(id: CaptionTemplateId): Boolean = when (id) {
        CaptionTemplateId.CODE_IDE_SPOTLIGHT,
        CaptionTemplateId.CODE_IDE_MULTIPLAYER,
        CaptionTemplateId.CODE_IDE_MACRO,
        CaptionTemplateId.CODE_IDE_BRIDGE,
        CaptionTemplateId.CRIMSON_CUTOUT,
        CaptionTemplateId.EDITORIAL_COLLAGE,
        CaptionTemplateId.GRUNGE_FLASH,
        CaptionTemplateId.MISTY_WORD_STACK,
        CaptionTemplateId.RGB_MONITOR,
        CaptionTemplateId.MATTE_WINDOW,
        CaptionTemplateId.CRIMSON_DOME_RAIN,
        CaptionTemplateId.THERMAL_RECEIPT,
        CaptionTemplateId.SPLIT_FLAP_BOARD,
        CaptionTemplateId.RISOGRAPH_OVERPRINT,
        CaptionTemplateId.DRAFTING_BLUEPRINT,
        CaptionTemplateId.CASSETTE_JCARD,
        CaptionTemplateId.TRANSIT_LED_STRIP,
        CaptionTemplateId.VINYL_TURNTABLE_3D,
        CaptionTemplateId.CHROME_MONOLITH_3D,
        CaptionTemplateId.CLOCKWORK_GEAR_3D,
        CaptionTemplateId.SPEECH_CADENCE_ESSAY,
        CaptionTemplateId.REFRACT_GLASS_LYRIC,
        CaptionTemplateId.WIRE_DESK_DISPATCH,
        CaptionTemplateId.KINETIC_REDACT_REVEAL,
        CaptionTemplateId.CHAPTER_INDEX_CARD,
        CaptionTemplateId.PULSE_WAVE_LYRIC,
        CaptionTemplateId.SHUTTER_DRAG_SERIF,
        CaptionTemplateId.ANALOG_TAPE -> true
        else -> false
    }

    private fun ensureWordsForLine(line: CaptionLine): CaptionLine {
        if (line.words.isNotEmpty()) return line
        if (cachedPreparedLineRef === line) {
            cachedPreparedLine?.let { return it }
        }
        val tokens = CaptionWordTiming.splitWords(line.text)
        val synthWords = CaptionWordTiming.interpolate(tokens, line.startTimeUs, line.endTimeUs, 0)
        val prepared = line.copy(words = synthWords)
        cachedPreparedLineRef = line
        cachedPreparedLine = prepared
        return prepared
    }

    private fun renderCustomTemplateLocked(
        templateId: CaptionTemplateId,
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        localMs: Long,
        beatGlow: Float,
        line: CaptionLine,
        style: CaptionStyle,
        playbackSpeed: Float,
        pacingMode: LyricsPacingMode,
        previousLines: List<CaptionLine>,
    ): Boolean = when (templateId) {
        CaptionTemplateId.CODE_IDE_SPOTLIGHT -> {
            val t = customIdeSpotlight ?: CodeIdeKineticTemplate(CodeIdeKineticTemplate.Variant.SPOTLIGHT_TUNNEL).also { customIdeSpotlight = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode, previousLines)
        }
        CaptionTemplateId.CODE_IDE_MULTIPLAYER -> {
            val t = customIdeMultiplayer ?: CodeIdeKineticTemplate(CodeIdeKineticTemplate.Variant.MULTIPLAYER_FLIP).also { customIdeMultiplayer = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode, previousLines)
        }
        CaptionTemplateId.CODE_IDE_MACRO -> {
            val t = customIdeMacro ?: CodeIdeKineticTemplate(CodeIdeKineticTemplate.Variant.MACRO_NOIR).also { customIdeMacro = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode, previousLines)
        }
        CaptionTemplateId.CODE_IDE_BRIDGE -> {
            val t = customIdeBridge ?: CodeIdeKineticTemplate(CodeIdeKineticTemplate.Variant.BRIDGE_3D).also { customIdeBridge = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode, previousLines)
        }
        CaptionTemplateId.CRIMSON_CUTOUT -> {
            val t = customCrimsonCutout ?: CrimsonCutoutDuotoneTemplate().also { customCrimsonCutout = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.EDITORIAL_COLLAGE -> {
            val t = customEditorialCollage ?: EditorialCollageTemplate().also { customEditorialCollage = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.GRUNGE_FLASH -> {
            val t = customGrungeFlash ?: GrungeFlashTemplate().also { customGrungeFlash = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.MISTY_WORD_STACK -> {
            val t = customMistyStack ?: MistyWordStackTemplate().also { customMistyStack = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.RGB_MONITOR -> {
            val t = customRgbMonitor ?: RgbMonitorEditorialTemplate().also { customRgbMonitor = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.MATTE_WINDOW -> {
            val t = customMatteWindow ?: MatteWindowTemplate().also { customMatteWindow = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.CRIMSON_DOME_RAIN -> {
            val t = customCrimsonDome ?: CrimsonDomeRainTemplate().also { customCrimsonDome = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, true, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.THERMAL_RECEIPT -> {
            val t = customThermalReceipt ?: ThermalReceiptTemplate().also { customThermalReceipt = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.SPLIT_FLAP_BOARD -> {
            val t = customSplitFlapBoard ?: SplitFlapBoardTemplate().also { customSplitFlapBoard = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.RISOGRAPH_OVERPRINT -> {
            val t = customRisographOverprint ?: RisographOverprintTemplate().also { customRisographOverprint = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.DRAFTING_BLUEPRINT -> {
            val t = customDraftingBlueprint ?: DraftingBlueprintTemplate().also { customDraftingBlueprint = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.CASSETTE_JCARD -> {
            val t = customCassetteJCard ?: CassetteJCardTemplate().also { customCassetteJCard = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.TRANSIT_LED_STRIP -> {
            val t = customTransitLedStrip ?: TransitLedStripTemplate().also { customTransitLedStrip = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.VINYL_TURNTABLE_3D -> {
            val t = customVinylTurntable3D ?: VinylTurntable3DTemplate().also { customVinylTurntable3D = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.CHROME_MONOLITH_3D -> {
            val t = customChromeMonolith3D ?: ChromeMonolith3DTemplate().also { customChromeMonolith3D = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.CLOCKWORK_GEAR_3D -> {
            val t = customClockworkGear3D ?: ClockworkGear3DTemplate().also { customClockworkGear3D = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.ANALOG_TAPE -> {
            val t = customAnalogTape3D ?: AnalogTape3DTemplate().also { customAnalogTape3D = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.SPEECH_CADENCE_ESSAY -> {
            val t = customSpeechCadenceEssay ?: SpeechCadenceEssayTemplate().also { customSpeechCadenceEssay = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, style, resolveFileTypeface(style.customFontPath), playbackSpeed, pacingMode)
        }
        CaptionTemplateId.REFRACT_GLASS_LYRIC -> {
            val t = customRefractGlassLyric ?: RefractGlassLyricTemplate().also { customRefractGlassLyric = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, style, resolveFileTypeface(style.customFontPath), playbackSpeed, pacingMode)
        }
        CaptionTemplateId.WIRE_DESK_DISPATCH -> {
            val t = customWireDeskDispatch ?: WireDeskDispatchTemplate().also { customWireDeskDispatch = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, style, resolveFileTypeface(style.customFontPath), playbackSpeed, pacingMode)
        }
        CaptionTemplateId.KINETIC_REDACT_REVEAL -> {
            val t = customKineticRedactReveal ?: KineticRedactRevealTemplate().also { customKineticRedactReveal = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, style, resolveFileTypeface(style.customFontPath), playbackSpeed, pacingMode)
        }
        CaptionTemplateId.CHAPTER_INDEX_CARD -> {
            val t = customChapterIndexCard ?: ChapterIndexCardTemplate().also { customChapterIndexCard = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, style, resolveFileTypeface(style.customFontPath), playbackSpeed, pacingMode)
        }
        CaptionTemplateId.PULSE_WAVE_LYRIC -> {
            val t = customPulseWaveLyric ?: PulseWaveLyricTemplate().also { customPulseWaveLyric = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, style, resolveFileTypeface(style.customFontPath), playbackSpeed, pacingMode)
        }
        CaptionTemplateId.SHUTTER_DRAG_SERIF -> {
            val t = customShutterDragSerif ?: ShutterDragLyricTemplate().also { customShutterDragSerif = it }
            t.draw(canvas, widthPx, heightPx, localMs, beatGlow, line, playbackSpeed, pacingMode)
        }
        else -> false
    }

    private fun collectPreviousLines(lines: List<CaptionLine>, localUs: Long): List<CaptionLine> {
        var lastBefore = -1
        for (i in lines.indices) {
            if (lines[i].startTimeUs <= localUs) {
                lastBefore = i
            } else {
                break
            }
        }
        if (lastBefore < 0) return emptyList()
        val from = max(0, lastBefore - 4)
        val out = ArrayList<CaptionLine>(lastBefore - from + 1)
        for (i in from..lastBefore) {
            out.add(ensureWordsForLine(lines[i]))
        }
        return out
    }

    private fun renderCustomIdleLocked(
        templateId: CaptionTemplateId,
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        localMs: Long,
        beatGlow: Float,
        previousLines: List<CaptionLine>,
        playbackSpeed: Float,
        pacingMode: LyricsPacingMode,
    ): Boolean = when (templateId) {
        CaptionTemplateId.CODE_IDE_SPOTLIGHT -> {
            val t = customIdeSpotlight ?: CodeIdeKineticTemplate(CodeIdeKineticTemplate.Variant.SPOTLIGHT_TUNNEL).also { customIdeSpotlight = it }
            t.drawIdle(canvas, widthPx, heightPx, localMs, beatGlow, previousLines, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.CODE_IDE_MULTIPLAYER -> {
            val t = customIdeMultiplayer ?: CodeIdeKineticTemplate(CodeIdeKineticTemplate.Variant.MULTIPLAYER_FLIP).also { customIdeMultiplayer = it }
            t.drawIdle(canvas, widthPx, heightPx, localMs, beatGlow, previousLines, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.CODE_IDE_MACRO -> {
            val t = customIdeMacro ?: CodeIdeKineticTemplate(CodeIdeKineticTemplate.Variant.MACRO_NOIR).also { customIdeMacro = it }
            t.drawIdle(canvas, widthPx, heightPx, localMs, beatGlow, previousLines, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.CODE_IDE_BRIDGE -> {
            val t = customIdeBridge ?: CodeIdeKineticTemplate(CodeIdeKineticTemplate.Variant.BRIDGE_3D).also { customIdeBridge = it }
            t.drawIdle(canvas, widthPx, heightPx, localMs, beatGlow, previousLines, playbackSpeed, pacingMode)
        }
        CaptionTemplateId.MATTE_WINDOW -> {
            val t = customMatteWindow ?: MatteWindowTemplate().also { customMatteWindow = it }
            t.drawIdle(canvas, widthPx, heightPx, localMs, beatGlow, playbackSpeed)
        }
        CaptionTemplateId.VINYL_TURNTABLE_3D -> {
            val t = customVinylTurntable3D ?: VinylTurntable3DTemplate().also { customVinylTurntable3D = it }
            t.drawIdle(canvas, widthPx, heightPx, localMs, beatGlow, playbackSpeed)
        }
        CaptionTemplateId.CHROME_MONOLITH_3D -> {
            val t = customChromeMonolith3D ?: ChromeMonolith3DTemplate().also { customChromeMonolith3D = it }
            t.drawIdle(canvas, widthPx, heightPx, localMs, beatGlow, playbackSpeed)
        }
        CaptionTemplateId.CLOCKWORK_GEAR_3D -> {
            val t = customClockworkGear3D ?: ClockworkGear3DTemplate().also { customClockworkGear3D = it }
            t.drawIdle(canvas, widthPx, heightPx, localMs, beatGlow, playbackSpeed)
        }
        CaptionTemplateId.ANALOG_TAPE -> {
            val t = customAnalogTape3D ?: AnalogTape3DTemplate().also { customAnalogTape3D = it }
            t.drawIdle(canvas, widthPx, heightPx, localMs, beatGlow, playbackSpeed)
        }
        else -> {
            val idle = ambientInterludeRenderer ?: AmbientInterludeStageRenderer().also { ambientInterludeRenderer = it }
            idle.draw(templateId, canvas, widthPx, heightPx, localMs, beatGlow, playbackSpeed)
        }
    }

    private inline fun withUserTransform(
        canvas: Canvas,
        style: CaptionStyle,
        widthPx: Int,
        heightPx: Int,
        crossinline drawBlock: () -> Boolean,
    ): Boolean {
        val xform = resolveUserTransform(style, widthPx, heightPx)
        if (xform.isIdentity) return drawBlock()
        val saveCount = canvas.save()
        canvas.translate(xform.translateX, xform.translateY)
        if (abs(xform.rotationDegrees) >= 0.05f) {
            canvas.rotate(xform.rotationDegrees, xform.pivotX, xform.pivotY)
        }
        if (abs(xform.scale - 1f) >= 0.001f) {
            canvas.scale(xform.scale, xform.scale, xform.pivotX, xform.pivotY)
        }
        return try {
            drawBlock()
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    internal data class CaptionTransformMatrix(
        val translateX: Float,
        val translateY: Float,
        val scale: Float,
        val pivotX: Float,
        val pivotY: Float,
        val rotationDegrees: Float = 0f,
    ) {
        val isIdentity: Boolean
            get() = abs(translateX) < 0.5f &&
                abs(translateY) < 0.5f &&
                abs(scale - 1f) < 0.001f &&
                abs(rotationDegrees) < 0.05f
    }

    companion object {
        /**
         * Templates whose dedicated renderers do not natively read [CaptionStyle.fontSizeScale]
         * or [CaptionStyle.yFraction] and therefore receive canvas-level scale & translation
         * around their natural focal anchor.
         */
        internal fun usesCanvasScaleAndYTransform(style: CaptionStyle): Boolean {
            if (!style.customMotionPackPath.isNullOrBlank()) return true
            return when (style.templateId) {
                CaptionTemplateId.CODE_IDE_SPOTLIGHT,
                CaptionTemplateId.CODE_IDE_MULTIPLAYER,
                CaptionTemplateId.CODE_IDE_MACRO,
                CaptionTemplateId.CODE_IDE_BRIDGE,
                CaptionTemplateId.CRIMSON_CUTOUT,
                CaptionTemplateId.EDITORIAL_COLLAGE,
                CaptionTemplateId.GRUNGE_FLASH,
                CaptionTemplateId.MISTY_WORD_STACK,
                CaptionTemplateId.RGB_MONITOR,
                CaptionTemplateId.MATTE_WINDOW,
                CaptionTemplateId.CRIMSON_DOME_RAIN,
                CaptionTemplateId.THERMAL_RECEIPT,
                CaptionTemplateId.SPLIT_FLAP_BOARD,
                CaptionTemplateId.RISOGRAPH_OVERPRINT,
                CaptionTemplateId.DRAFTING_BLUEPRINT,
                CaptionTemplateId.CASSETTE_JCARD,
                CaptionTemplateId.TRANSIT_LED_STRIP,
                CaptionTemplateId.VINYL_TURNTABLE_3D,
                CaptionTemplateId.CHROME_MONOLITH_3D,
                CaptionTemplateId.CLOCKWORK_GEAR_3D,
                CaptionTemplateId.ANALOG_TAPE,
                CaptionTemplateId.SHUTTER_DRAG_SERIF -> true
                else -> false
            }
        }

        /**
         * Computes the deterministic canvas transform for [style] on a [widthPx]x[heightPx] frame.
         * Shared identically by live preview ([LiveCaptionPreviewOverlay]) and export
         * ([Media3VideoExporter] -> [ExportOverlayCompositor]).
         */
        internal fun resolveUserTransform(
            style: CaptionStyle,
            widthPx: Int,
            heightPx: Int,
        ): CaptionTransformMatrix {
            val safeX = (if (style.xFraction.isFinite()) style.xFraction else 0.5f).coerceIn(0.05f, 0.95f)
            val safeRot = if (style.rotationDegrees.isFinite()) ((style.rotationDegrees % 360f) + 360f) % 360f else 0f
            val normalizedRot = if (safeRot > 180f) safeRot - 360f else safeRot
            val tx = (safeX - 0.5f) * widthPx
            if (!usesCanvasScaleAndYTransform(style)) {
                val safeYNative = (if (style.yFraction.isFinite()) style.yFraction else 0.78f).coerceIn(0.05f, 0.95f)
                return CaptionTransformMatrix(
                    translateX = tx,
                    translateY = 0f,
                    scale = 1f,
                    pivotX = widthPx * 0.5f,
                    pivotY = heightPx * safeYNative,
                    rotationDegrees = normalizedRot,
                )
            }
            val defaultStyle = if (!style.customMotionPackPath.isNullOrBlank()) {
                CaptionStyle(fontSizeScale = 1.0f, yFraction = 0.50f)
            } else {
                CaptionPresets.defaultStyleFor(style.templateId)
            }
            val baseScale = defaultStyle.fontSizeScale.coerceIn(0.4f, 2.5f)
            val safeScale = (if (style.fontSizeScale.isFinite()) style.fontSizeScale else baseScale).coerceIn(0.4f, 2.5f)
            val relScale = (safeScale / baseScale).coerceIn(0.35f, 3.0f)
            val baseY = defaultStyle.yFraction.coerceIn(0.05f, 0.95f)
            val safeY = (if (style.yFraction.isFinite()) style.yFraction else baseY).coerceIn(0.05f, 0.95f)
            return CaptionTransformMatrix(
                translateX = tx,
                translateY = (safeY - baseY) * heightPx,
                scale = relScale,
                pivotX = widthPx * 0.5f,
                pivotY = heightPx * baseY,
                rotationDegrees = normalizedRot,
            )
        }

        /**
         * Typography-aware minimum word-gap floor preventing word collisions on condensed,
         * italic-skewed, or active-popping templates (e.g., MIDNIGHT_RIDE).
         * Shared by live preview and ExportOverlayCompositor via CaptionCanvasRenderer.
         */
        internal fun computeWordSpaceWidthPx(
            measuredSpacePx: Float,
            textSizePx: Float,
            textSkewX: Float,
            activePop: Float,
            isCondensed: Boolean,
        ): Float {
            val safeMeasured = if (measuredSpacePx.isFinite()) max(0f, measuredSpacePx) else 0f
            val safeSize = if (textSizePx.isFinite()) max(0f, textSizePx) else 0f
            val safeSkew = if (textSkewX.isFinite()) abs(textSkewX) else 0f
            val safePop = if (activePop.isFinite()) max(0f, activePop - 1f) else 0f
            val baseRatio = if (isCondensed) 0.28f else 0.22f
            val dynamicMargin = if (isCondensed || safeSkew > 0.01f) 0.05f else 0f
            val minFloor = safeSize * (baseRatio + safeSkew * 0.55f + safePop * 0.45f + dynamicMargin)
            return max(safeMeasured, minFloor)
        }
    }

    private fun buildFontFaces(): Array<Typeface> {
        val kinds = KineticFont.values()
        return Array(kinds.size) { idx ->
            when (kinds[idx]) {
                KineticFont.CONDENSED_BOLD -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
                KineticFont.SANS_BOLD -> Typeface.create("sans-serif", Typeface.BOLD)
                KineticFont.SANS_BLACK -> Typeface.create("sans-serif-black", Typeface.NORMAL)
                KineticFont.ROUNDED_BOLD -> Typeface.create("sans-serif-rounded", Typeface.BOLD)
                KineticFont.SERIF -> Typeface.create("serif", Typeface.NORMAL)
                KineticFont.MONO -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                KineticFont.SANS_MEDIUM -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                KineticFont.SANS_LIGHT -> Typeface.create("sans-serif-light", Typeface.NORMAL)
            }
        }
    }
}
