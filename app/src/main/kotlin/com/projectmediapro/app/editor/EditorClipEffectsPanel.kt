package com.projectmediapro.app.editor

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectmediapro.app.R
import com.projectmediapro.app.data.media.CubeLutStorage
import com.projectmediapro.app.playback.effects.CornerPinMath
import com.projectmediapro.app.playback.effects.DepthBlurRegistry
import com.projectmediapro.core.model.Clip
import com.projectmediapro.core.model.ClipTransition
import com.projectmediapro.core.model.ClipVisualEffects
import com.projectmediapro.core.model.CornerPinConfig
import com.projectmediapro.core.model.CustomLutConfig
import com.projectmediapro.core.model.DepthBlurConfig
import com.projectmediapro.core.model.GlowConfig
import com.projectmediapro.core.model.MotionBlurConfig
import com.projectmediapro.core.model.RainBlurType
import com.projectmediapro.core.model.RainGlassConfig
import com.projectmediapro.core.model.RainGlassPreset
import com.projectmediapro.core.model.VideoFilterPreset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Tabbed progressive-disclosure categories for Effects & Color (P1-B).
 */
enum class ClipEffectsTab(val label: String) {
    FILTERS("Filters"),
    ADJUST("Adjust"),
    EFFECTS("Effects"),
    TRANSITIONS("Transitions"),
}

/**
 * Docked Effects & Color editor panel:
 * - Pinned 4-tab bar ([ClipEffectsTab]: Filters, Adjust, Effects, Transitions)
 * - Shared [PrecisionSliderRow] with distinct zero-vs-active state, double-tap reset, and tap-to-type numeric entry
 * - Rare GPU effects (Raindrop Glass, Glow/Bloom, 4-Point CornerPin) tucked under an expandable "Advanced" disclosure
 * - Live preview updates immediately without dismissing the docked panel
 */
@Composable
internal fun ClipEffectsSheet(
    clip: Clip,
    onEvent: (EditorEvent) -> Unit,
    onDismiss: () -> Unit,
    showEmbeddedHeader: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val init = (clip.visualEffects ?: ClipVisualEffects()).sanitized()
    val initRain = init.rainGlass ?: RainGlassConfig()
    val initGlow = init.glow ?: GlowConfig()
    val initCornerPin = (init.cornerPin ?: CornerPinConfig()).sanitized()
    val initDepthBlur = (init.depthBlur ?: DepthBlurConfig()).sanitized()
    val depthModelReady by DepthBlurRegistry.isModelAvailableFlow.collectAsStateWithLifecycle()
    val initBlur = init.motionBlur ?: MotionBlurConfig()
    val initLut = init.customLut ?: CustomLutConfig()

    var filter by remember(clip.id) { mutableStateOf(init.filter) }
    var lookIntensity by remember(clip.id) { mutableFloatStateOf(init.lookIntensity) }
    var customLutId by remember(clip.id) { mutableStateOf(initLut.lutId) }
    var customLutName by remember(clip.id) { mutableStateOf(initLut.displayName) }
    var customLutIntensity by remember(clip.id) { mutableFloatStateOf(initLut.intensity) }
    var availableLuts by remember { mutableStateOf<List<com.projectmediapro.app.data.media.StoredCubeLut>>(emptyList()) }
    LaunchedEffect(Unit) {
        availableLuts = withContext(Dispatchers.IO) { CubeLutStorage.listLuts(context) }
    }
    var lutStatusMessage by remember(clip.id) { mutableStateOf<String?>(null) }
    var importingLut by remember { mutableStateOf(false) }

    val lutPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) {
            importingLut = false
            return@rememberLauncherForActivityResult
        }
        importingLut = true
        lutStatusMessage = null
        scope.launch {
            try {
                val importedList = withContext(Dispatchers.IO) {
                    CubeLutStorage.importAllFromUri(context, uri)
                }
                val firstImported = importedList.first()
                val refreshed = withContext(Dispatchers.IO) {
                    CubeLutStorage.listLuts(context)
                }
                availableLuts = refreshed
                customLutId = firstImported.id
                customLutName = firstImported.title
                if (customLutIntensity <= 0.01f) customLutIntensity = 1f
                lutStatusMessage = if (importedList.size == 1) {
                    "Imported \"${firstImported.title}\" (${firstImported.size}³)"
                } else {
                    "Imported ${importedList.size} LUTs (selected \"${firstImported.title}\")"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lutStatusMessage = e.message ?: "Could not import .cube LUT."
            } finally {
                importingLut = false
            }
        }
    }
    var brightness by remember(clip.id) { mutableFloatStateOf(init.brightness) }
    var contrast by remember(clip.id) { mutableFloatStateOf(init.contrast) }
    var highlights by remember(clip.id) { mutableFloatStateOf(init.highlights) }
    var shadows by remember(clip.id) { mutableFloatStateOf(init.shadows) }
    var saturation by remember(clip.id) { mutableFloatStateOf(init.saturation) }
    var warmth by remember(clip.id) { mutableFloatStateOf(init.warmth) }
    var tint by remember(clip.id) { mutableFloatStateOf(init.tint) }
    var vignette by remember(clip.id) { mutableFloatStateOf(init.vignette) }
    var sharpen by remember(clip.id) { mutableFloatStateOf(init.sharpen) }
    var filmGrain by remember(clip.id) { mutableFloatStateOf(init.filmGrain) }
    var halation by remember(clip.id) { mutableFloatStateOf(init.halation) }
    var halftone by remember(clip.id) { mutableFloatStateOf(init.halftone) }
    var flowWarp by remember(clip.id) { mutableFloatStateOf(init.flowWarp) }
    var flowAura by remember(clip.id) { mutableFloatStateOf(init.flowAura) }
    var selectiveHueStrength by remember(clip.id) { mutableFloatStateOf(init.selectiveHueStrength) }
    var selectiveHueTarget by remember(clip.id) { mutableFloatStateOf(init.selectiveHueTarget) }
    var crtRetro by remember(clip.id) { mutableFloatStateOf(init.crtRetro) }
    var slitScan by remember(clip.id) { mutableFloatStateOf(init.slitScan) }
    var deletingLutId by remember { mutableStateOf<String?>(null) }

    var rainEnabled by remember(clip.id) { mutableStateOf(initRain.enabled) }
    var rainPreset by remember(clip.id) { mutableStateOf(initRain.preset) }
    var rainDensity by remember(clip.id) { mutableFloatStateOf(initRain.density) }
    var rainDropSize by remember(clip.id) { mutableFloatStateOf(initRain.dropSize) }
    var rainFallSpeed by remember(clip.id) { mutableFloatStateOf(initRain.fallSpeed) }
    var rainRefraction by remember(clip.id) { mutableFloatStateOf(initRain.refraction) }
    var rainFogBlur by remember(clip.id) { mutableFloatStateOf(initRain.fogBlur) }
    var rainGloss by remember(clip.id) { mutableFloatStateOf(initRain.gloss) }
    var rainBlurType by remember(clip.id) { mutableStateOf(initRain.blurType) }

    var glowEnabled by remember(clip.id) { mutableStateOf(initGlow.enabled) }
    var glowScattering by remember(clip.id) { mutableFloatStateOf(initGlow.scattering) }
    var glowThreshold by remember(clip.id) { mutableFloatStateOf(initGlow.threshold) }
    var glowIntensity by remember(clip.id) { mutableFloatStateOf(initGlow.intensity) }
    var glowColorArgb by remember(clip.id) { mutableIntStateOf(initGlow.glowColorArgb) }

    var cpEnabled by remember(clip.id) { mutableStateOf(initCornerPin.enabled) }
    var cpTlX by remember(clip.id) { mutableFloatStateOf(initCornerPin.topLeftX) }
    var cpTlY by remember(clip.id) { mutableFloatStateOf(initCornerPin.topLeftY) }
    var cpTrX by remember(clip.id) { mutableFloatStateOf(initCornerPin.topRightX) }
    var cpTrY by remember(clip.id) { mutableFloatStateOf(initCornerPin.topRightY) }
    var cpBlX by remember(clip.id) { mutableFloatStateOf(initCornerPin.bottomLeftX) }
    var cpBlY by remember(clip.id) { mutableFloatStateOf(initCornerPin.bottomLeftY) }
    var cpBrX by remember(clip.id) { mutableFloatStateOf(initCornerPin.bottomRightX) }
    var cpBrY by remember(clip.id) { mutableFloatStateOf(initCornerPin.bottomRightY) }
    var cpFeather by remember(clip.id) { mutableFloatStateOf(initCornerPin.edgeFeather) }
    var activeCornerIdx by remember(clip.id) { mutableIntStateOf(-1) }

    var depthBlurEnabled by remember(clip.id) { mutableStateOf(initDepthBlur.enabled) }
    var depthBlurStrength by remember(clip.id) { mutableFloatStateOf(initDepthBlur.blurStrength) }
    var depthFocalDepth by remember(clip.id) { mutableFloatStateOf(initDepthBlur.focalDepth) }
    var depthFocusRange by remember(clip.id) { mutableFloatStateOf(initDepthBlur.focusRange) }
    var depthParallaxStrength by remember(clip.id) { mutableFloatStateOf(initDepthBlur.parallaxStrength) }
    var depthParallaxSpeed by remember(clip.id) { mutableFloatStateOf(initDepthBlur.parallaxSpeed) }
    var depthInvertFocus by remember(clip.id) { mutableStateOf(initDepthBlur.invertFocus) }

    var blurIntensity by remember(clip.id) { mutableFloatStateOf(initBlur.intensity) }
    var transitionIn by remember(clip.id) { mutableStateOf(init.transitionIn) }
    var fadeInMs by remember(clip.id) { mutableFloatStateOf(init.fadeInMs.toFloat()) }
    var transitionOut by remember(clip.id) { mutableStateOf(init.transitionOut) }
    var fadeOutMs by remember(clip.id) { mutableFloatStateOf(init.fadeOutMs.toFloat()) }

    fun applyRainPreset(preset: RainGlassPreset) {
        val cfg = RainGlassConfig.forPreset(preset = preset, enabled = rainEnabled, blurType = rainBlurType)
        rainPreset = cfg.preset
        rainDensity = cfg.density
        rainDropSize = cfg.dropSize
        rainFallSpeed = cfg.fallSpeed
        rainRefraction = cfg.refraction
        rainFogBlur = cfg.fogBlur
        rainGloss = cfg.gloss
    }

    fun buildEffects(): ClipVisualEffects = init.copy(
        filter = filter,
        lookIntensity = lookIntensity,
        brightness = brightness,
        contrast = contrast,
        highlights = highlights,
        shadows = shadows,
        saturation = saturation,
        warmth = warmth,
        tint = tint,
        vignette = vignette,
        sharpen = sharpen,
        filmGrain = filmGrain,
        halation = halation,
        halftone = halftone,
        flowWarp = flowWarp,
        flowAura = flowAura,
        selectiveHueStrength = selectiveHueStrength,
        selectiveHueTarget = selectiveHueTarget,
        crtRetro = crtRetro,
        slitScan = slitScan,
        transitionIn = transitionIn,
        fadeInMs = if (transitionIn == ClipTransition.NONE) 0L else fadeInMs.roundToInt().toLong(),
        transitionOut = transitionOut,
        fadeOutMs = if (transitionOut == ClipTransition.NONE) 0L else fadeOutMs.roundToInt().toLong(),
        rainGlass = RainGlassConfig(
            enabled = rainEnabled,
            preset = rainPreset,
            density = rainDensity,
            dropSize = rainDropSize,
            fallSpeed = rainFallSpeed,
            refraction = rainRefraction,
            fogBlur = rainFogBlur,
            gloss = rainGloss,
            blurType = rainBlurType,
        ),
        glow = GlowConfig(
            enabled = glowEnabled,
            scattering = glowScattering,
            threshold = glowThreshold,
            intensity = glowIntensity,
            glowColorArgb = glowColorArgb,
        ),
        motionBlur = MotionBlurConfig(
            intensity = blurIntensity,
            angleDegrees = initBlur.angleDegrees,
        ),
        customLut = if (customLutId.isNotBlank()) {
            CustomLutConfig(
                lutId = customLutId,
                displayName = customLutName,
                intensity = customLutIntensity,
            )
        } else {
            null
        },
        cornerPin = CornerPinConfig(
            enabled = cpEnabled,
            topLeftX = cpTlX,
            topLeftY = cpTlY,
            topRightX = cpTrX,
            topRightY = cpTrY,
            bottomLeftX = cpBlX,
            bottomLeftY = cpBlY,
            bottomRightX = cpBrX,
            bottomRightY = cpBrY,
            edgeFeather = cpFeather,
        ).sanitized().takeUnless { it.isIdentity },
        depthBlur = DepthBlurConfig(
            enabled = depthBlurEnabled,
            blurStrength = depthBlurStrength,
            focalDepth = depthFocalDepth,
            focusRange = depthFocusRange,
            parallaxStrength = depthParallaxStrength,
            parallaxSpeed = depthParallaxSpeed,
            invertFocus = depthInvertFocus,
        ).sanitized().takeUnless { it.isIdentity },
    )


    var activeTab by remember(clip.id) { mutableStateOf(ClipEffectsTab.FILTERS) }
    var showAdvancedEffects by remember(clip.id) {
        mutableStateOf(depthBlurEnabled || rainEnabled || glowEnabled || cpEnabled)
    }

    fun emitLiveEffects() {
        onEvent(EditorEvent.ApplyClipEffects(buildEffects(), keepDialogOpen = true))
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (showEmbeddedHeader) {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                SheetHeaderRow(title = "Effects & Color", onDismiss = onDismiss)
            }
        }

        // Pinned Tab Row (always visible while body scrolls)
        TabRow(
            selectedTabIndex = activeTab.ordinal,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.primary,
            modifier = Modifier.fillMaxWidth(),
        ) {
            ClipEffectsTab.entries.forEach { tab ->
                Tab(
                    selected = activeTab == tab,
                    onClick = { activeTab = tab },
                    text = {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                        )
                    },
                )
            }
        }

        // Scrollable Tab Body
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (activeTab) {
                ClipEffectsTab.FILTERS -> {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Color Look & Grade", style = MaterialTheme.typography.labelMedium)
            TextButton(
                onClick = {
                    filter = VideoFilterPreset.NONE
                    lookIntensity = 1f
                    customLutId = ""
                    customLutName = ""
                    customLutIntensity = 1f
                    brightness = 0f
                    contrast = 0f
                    highlights = 0f
                    shadows = 0f
                    saturation = 0f
                    warmth = 0f
                    tint = 0f
                    vignette = 0f
                    sharpen = 0f
                    filmGrain = 0f
                    halation = 0f
                    halftone = 0f
                    flowWarp = 0f
                    flowAura = 0f
                    selectiveHueStrength = 0f
                    selectiveHueTarget = 0f
                    crtRetro = 0f
                    slitScan = 0f
                    emitLiveEffects()
                },
            ) {
                Text("Reset Color")
            }
        }
        LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items = VideoFilterPreset.entries, key = { it.name }) { preset ->
                EditorThumbnailCard(
                    spec = EditorThumbnailCatalog.forFilter(preset),
                    selected = filter == preset,
                    onClick = {
                        filter = preset
                        if (preset != VideoFilterPreset.NONE && lookIntensity <= 0.01f) {
                            lookIntensity = 1f
                        }
                        emitLiveEffects()
                    },
                )
            }
        }
        if (filter != VideoFilterPreset.NONE) {
            LabeledSlider("Look Strength", "${(lookIntensity * 100).roundToInt()}%", lookIntensity, 0f..1f, onValueChangeFinished = { emitLiveEffects() }) { lookIntensity = it }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("3D LUTs (.cube)", style = MaterialTheme.typography.labelMedium)
            TextButton(
                enabled = !importingLut && deletingLutId == null,
                onClick = {
                    importingLut = true
                    try {
                        lutPickerLauncher.launch(arrayOf("*/*"))
                    } catch (_: android.content.ActivityNotFoundException) {
                        importingLut = false
                        lutStatusMessage = "No file picker available on this device."
                    }
                },
            ) {
                Text(if (importingLut) "Importing..." else "Import .cube / .zip")
            }
        }
        LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item(key = "lut_none") {
                FilterChip(
                    selected = customLutId.isBlank(),
                    enabled = !importingLut && deletingLutId == null,
                    onClick = {
                        customLutId = ""
                        customLutName = ""
                        emitLiveEffects()
                    },
                    label = { Text("None") },
                )
            }
            items(items = availableLuts, key = { "lut_${it.id}" }) { lut ->
                FilterChip(
                    selected = customLutId == lut.id,
                    enabled = deletingLutId != lut.id && !importingLut,
                    onClick = {
                        customLutId = lut.id
                        customLutName = lut.title
                        if (customLutIntensity <= 0.01f) customLutIntensity = 1f
                        emitLiveEffects()
                    },
                    label = { Text(lut.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = if (lut.isBuiltIn) {
                        null
                    } else {
                        {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clickable(enabled = deletingLutId == null && !importingLut, role = Role.Button) {
                                    deletingLutId = lut.id
                                    scope.launch {
                                        try {
                                            val deleted = withContext(Dispatchers.IO) {
                                                CubeLutStorage.deleteLut(context, lut.id)
                                            }
                                            if (deleted) {
                                                if (customLutId == lut.id) {
                                                    customLutId = ""
                                                    customLutName = ""
                                                    emitLiveEffects()
                                                }
                                                lutStatusMessage = "Deleted LUT: ${lut.title}"
                                            } else {
                                                lutStatusMessage = "Could not delete LUT: ${lut.title}."
                                            }
                                            availableLuts = withContext(Dispatchers.IO) {
                                                CubeLutStorage.listLuts(context)
                                            }
                                        } catch (e: kotlinx.coroutines.CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            lutStatusMessage = e.message ?: "Could not delete LUT."
                                        } finally {
                                            deletingLutId = null
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                                Icon(
                                    imageVector = Icons.Rounded.Delete,
                                    contentDescription = "Delete ${lut.title}",
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    },
                )
            }
        }
        if (customLutId.isNotBlank()) {
            LabeledSlider(
                label = "LUT Strength",
                valueText = "${(customLutIntensity * 100).roundToInt()}%",
                value = customLutIntensity,
                range = 0f..1f,
                onValueChangeFinished = { emitLiveEffects() },
            ) { customLutIntensity = it }
        }
        lutStatusMessage?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }


                }
                ClipEffectsTab.ADJUST -> {
                    Text(
                        text = "Double-tap any slider to reset • Tap value to type",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    PrecisionSliderRow(
                        label = "Brightness",
                        value = brightness,
                        defaultValue = 0f,
                        range = -0.5f..0.5f,
                        valueText = "${(brightness * 200).roundToInt()}%",
                        displayMultiplier = 200f,
                        valueUnitSuffix = "%",
                        onValueChange = { brightness = it },
                        onValueChangeFinished = { emitLiveEffects() },
                    )
                    PrecisionSliderRow(
                        label = "Contrast",
                        value = contrast,
                        defaultValue = 0f,
                        range = -0.5f..0.5f,
                        valueText = "${(contrast * 200).roundToInt()}%",
                        displayMultiplier = 200f,
                        valueUnitSuffix = "%",
                        onValueChange = { contrast = it },
                        onValueChangeFinished = { emitLiveEffects() },
                    )
                    PrecisionSliderRow(
                        label = "Highlights",
                        value = highlights,
                        defaultValue = 0f,
                        range = -1f..1f,
                        valueText = "${(highlights * 100).roundToInt()}%",
                        displayMultiplier = 100f,
                        valueUnitSuffix = "%",
                        onValueChange = { highlights = it },
                        onValueChangeFinished = { emitLiveEffects() },
                    )
                    PrecisionSliderRow(
                        label = "Shadows",
                        value = shadows,
                        defaultValue = 0f,
                        range = -1f..1f,
                        valueText = "${(shadows * 100).roundToInt()}%",
                        displayMultiplier = 100f,
                        valueUnitSuffix = "%",
                        onValueChange = { shadows = it },
                        onValueChangeFinished = { emitLiveEffects() },
                    )
                    PrecisionSliderRow(
                        label = "Saturation",
                        value = saturation,
                        defaultValue = 0f,
                        range = -100f..100f,
                        valueText = "${saturation.roundToInt()}%",
                        displayMultiplier = 1f,
                        valueUnitSuffix = "%",
                        onValueChange = { saturation = it },
                        onValueChangeFinished = { emitLiveEffects() },
                    )
                    PrecisionSliderRow(
                        label = "Warmth",
                        value = warmth,
                        defaultValue = 0f,
                        range = -0.5f..0.5f,
                        valueText = "${(warmth * 200).roundToInt()}%",
                        displayMultiplier = 200f,
                        valueUnitSuffix = "%",
                        onValueChange = { warmth = it },
                        onValueChangeFinished = { emitLiveEffects() },
                    )
                    PrecisionSliderRow(
                        label = "Tint",
                        value = tint,
                        defaultValue = 0f,
                        range = -0.5f..0.5f,
                        valueText = "${(tint * 200).roundToInt()}%",
                        displayMultiplier = 200f,
                        valueUnitSuffix = "%",
                        onValueChange = { tint = it },
                        onValueChangeFinished = { emitLiveEffects() },
                    )
                    PrecisionSliderRow(
                        label = "Vignette",
                        value = vignette,
                        defaultValue = 0f,
                        range = 0f..1f,
                        valueText = "${(vignette * 100).roundToInt()}%",
                        displayMultiplier = 100f,
                        valueUnitSuffix = "%",
                        onValueChange = { vignette = it },
                        onValueChangeFinished = { emitLiveEffects() },
                    )
                    PrecisionSliderRow(
                        label = "Sharpen",
                        value = sharpen,
                        defaultValue = 0f,
                        range = 0f..1f,
                        valueText = "${(sharpen * 100).roundToInt()}%",
                        displayMultiplier = 100f,
                        valueUnitSuffix = "%",
                        onValueChange = { sharpen = it },
                        onValueChangeFinished = { emitLiveEffects() },
                    )
                }
                ClipEffectsTab.EFFECTS -> {
                    PrecisionSliderRow(
                        label = "Film Grain",
                        value = filmGrain,
                        defaultValue = 0f,
                        range = 0f..1f,
                        valueText = "${(filmGrain * 100).roundToInt()}%",
                        displayMultiplier = 100f,
                        valueUnitSuffix = "%",
                        onValueChange = { filmGrain = it },
                        onValueChangeFinished = { emitLiveEffects() },
                    )
                    PrecisionSliderRow(
                        label = "Halation",
                        value = halation,
                        defaultValue = 0f,
                        range = 0f..1f,
                        valueText = "${(halation * 100).roundToInt()}%",
                        displayMultiplier = 100f,
                        valueUnitSuffix = "%",
                        onValueChange = { halation = it },
                        onValueChangeFinished = { emitLiveEffects() },
                    )
                    PrecisionSliderRow(
                        label = "Halftone",
                        value = halftone,
                        defaultValue = 0f,
                        range = 0f..1f,
                        valueText = "${(halftone * 100).roundToInt()}%",
                        displayMultiplier = 100f,
                        valueUnitSuffix = "%",
                        onValueChange = { halftone = it },
                        onValueChangeFinished = { emitLiveEffects() },
                    )
                    PrecisionSliderRow(
                        label = "Flow Warp",
                        value = flowWarp,
                        defaultValue = 0f,
                        range = 0f..1f,
                        valueText = "${(flowWarp * 100).roundToInt()}%",
                        displayMultiplier = 100f,
                        valueUnitSuffix = "%",
                        onValueChange = { flowWarp = it },
                        onValueChangeFinished = { emitLiveEffects() },
                    )
                    PrecisionSliderRow(
                        label = "Flow Aura",
                        value = flowAura,
                        defaultValue = 0f,
                        range = 0f..1f,
                        valueText = "${(flowAura * 100).roundToInt()}%",
                        displayMultiplier = 100f,
                        valueUnitSuffix = "%",
                        onValueChange = { flowAura = it },
                        onValueChangeFinished = { emitLiveEffects() },
                    )
        Text("Selective Color (HueCorrect)", style = MaterialTheme.typography.labelMedium)
        val huePresets = remember {
            listOf(
                "Red" to 0f,
                "Yellow" to 60f,
                "Green" to 120f,
                "Cyan" to 180f,
                "Blue" to 240f,
                "Magenta" to 300f,
            )
        }
        LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items = huePresets, key = { it.first }) { (label, deg) ->
                val selected = kotlin.math.abs(selectiveHueTarget - deg) < 15f ||
                    (deg == 0f && selectiveHueTarget >= 345f)
                FilterChip(
                    selected = selected,
                    onClick = {
                        selectiveHueTarget = deg
                        if (selectiveHueStrength < 0.05f) {
                            selectiveHueStrength = 0.5f
                        }
                        emitLiveEffects()
                    },
                    label = { Text(label) },
                )
            }
        }
        LabeledSlider(
            label = "Selective Color",
            valueText = "${(selectiveHueStrength * 100).roundToInt()}%",
            value = selectiveHueStrength,
            range = 0f..1f,
            onValueChangeFinished = { emitLiveEffects() },
        ) { selectiveHueStrength = it }
        if (selectiveHueStrength > 0.01f) {
            LabeledSlider(
                label = "Hue Target",
                valueText = "${selectiveHueTarget.roundToInt()}°",
                value = selectiveHueTarget,
                range = 0f..360f,
                onValueChangeFinished = { emitLiveEffects() },
            ) { selectiveHueTarget = it }
        }
        LabeledSlider("CRT Retro", "${(crtRetro * 100).roundToInt()}%", crtRetro, 0f..1f, onValueChangeFinished = { emitLiveEffects() }) { crtRetro = it }
        LabeledSlider("Slit-Scan", "${(slitScan * 100).roundToInt()}%", slitScan, 0f..1f, onValueChangeFinished = { emitLiveEffects() }) { slitScan = it }
        LabeledSlider("Motion Blur", "${(blurIntensity * 100).roundToInt()}%", blurIntensity, 0f..1f, onValueChangeFinished = { emitLiveEffects() }) { blurIntensity = it }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    // Progressive Disclosure: Rare GPU Effects (Raindrop Glass, Glow/Bloom, 4-Point CornerPin)
                    val activeAdvCount = (if (depthBlurEnabled) 1 else 0) + (if (rainEnabled) 1 else 0) + (if (glowEnabled) 1 else 0) + (if (cpEnabled) 1 else 0)
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { showAdvancedEffects = !showAdvancedEffects },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = if (activeAdvCount > 0) {
                                    "Advanced GPU FX ($activeAdvCount active)"
                                } else {
                                    "Advanced GPU FX (Depth Blur, Raindrop, Glow, CornerPin)"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Icon(
                                imageVector = if (showAdvancedEffects) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (showAdvancedEffects) "Collapse advanced effects" else "Expand advanced effects",
                            )
                        }
                    }
                    if (showAdvancedEffects) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant,
                    RoundedCornerShape(14.dp),
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = depthBlurEnabled,
                        role = Role.Switch,
                        onValueChange = { enabled ->
                            depthBlurEnabled = enabled
                            emitLiveEffects()
                        },
                    ),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.editor_depth_blur_title),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = stringResource(
                            if (depthModelReady) R.string.editor_depth_blur_ready
                            else R.string.editor_depth_blur_missing,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (depthModelReady) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                Switch(
                    checked = depthBlurEnabled,
                    onCheckedChange = null,
                )
            }
            if (depthBlurEnabled) {
                val depthPresets = remember {
                    listOf(
                        "Portrait" to DepthBlurConfig.PORTRAIT,
                        "Macro" to DepthBlurConfig.MACRO,
                        "2.5D Ken Burns" to DepthBlurConfig.PARALLAX_2_5D,
                        "Dreamy Parallax" to DepthBlurConfig.DREAMY_PARALLAX,
                    )
                }
                LazyRow(
                    modifier = Modifier.fillMaxWidth().horizontalEdgeFade(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(items = depthPresets, key = { it.first }) { (label, preset) ->
                        val isSelected = kotlin.math.abs(depthBlurStrength - preset.blurStrength) < 0.02f &&
                            kotlin.math.abs(depthFocalDepth - preset.focalDepth) < 0.02f &&
                            kotlin.math.abs(depthFocusRange - preset.focusRange) < 0.02f &&
                            kotlin.math.abs(depthParallaxStrength - preset.parallaxStrength) < 0.02f &&
                            depthInvertFocus == preset.invertFocus
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                depthBlurStrength = preset.blurStrength
                                depthFocalDepth = preset.focalDepth
                                depthFocusRange = preset.focusRange
                                depthParallaxStrength = preset.parallaxStrength
                                depthParallaxSpeed = preset.parallaxSpeed
                                depthInvertFocus = preset.invertFocus
                                emitLiveEffects()
                            },
                            label = { Text(label) },
                        )
                    }
                }
                LabeledSlider(
                    label = stringResource(R.string.editor_depth_blur_strength),
                    valueText = "${(depthBlurStrength * 100f).roundToInt()}%",
                    value = depthBlurStrength,
                    range = 0f..1f,
                    onValueChangeFinished = { emitLiveEffects() },
                ) { depthBlurStrength = it }
                LabeledSlider(
                    label = stringResource(R.string.editor_depth_blur_focal_plane),
                    valueText = "${(depthFocalDepth * 100f).roundToInt()}%",
                    value = depthFocalDepth,
                    range = 0f..1f,
                    onValueChangeFinished = { emitLiveEffects() },
                ) { depthFocalDepth = it }
                LabeledSlider(
                    label = stringResource(R.string.editor_depth_blur_focus_band),
                    valueText = "${(depthFocusRange * 100f).roundToInt()}%",
                    value = depthFocusRange,
                    range = DepthBlurConfig.MIN_FOCUS_RANGE..DepthBlurConfig.MAX_FOCUS_RANGE,
                    onValueChangeFinished = { emitLiveEffects() },
                ) { depthFocusRange = it }
                LabeledSlider(
                    label = stringResource(R.string.editor_depth_blur_parallax),
                    valueText = "${(depthParallaxStrength * 100f).roundToInt()}%",
                    value = depthParallaxStrength,
                    range = 0f..1f,
                    onValueChangeFinished = { emitLiveEffects() },
                ) { depthParallaxStrength = it }
                if (depthParallaxStrength > 0.01f) {
                    LabeledSlider(
                        label = stringResource(R.string.editor_depth_blur_parallax_speed),
                        valueText = String.format(Locale.US, "%.2fx", depthParallaxSpeed),
                        value = depthParallaxSpeed,
                        range = DepthBlurConfig.MIN_PARALLAX_SPEED..DepthBlurConfig.MAX_PARALLAX_SPEED,
                        onValueChangeFinished = { emitLiveEffects() },
                    ) { depthParallaxSpeed = it }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = depthInvertFocus,
                            role = Role.Switch,
                            onValueChange = { inv ->
                                depthInvertFocus = inv
                                emitLiveEffects()
                            },
                        ),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.editor_depth_blur_invert),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Switch(
                        checked = depthInvertFocus,
                        onCheckedChange = null,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Raindrop Glass", style = MaterialTheme.typography.titleSmall)
            Switch(checked = rainEnabled, onCheckedChange = { rainEnabled = it; emitLiveEffects() })
        }

        if (rainEnabled) {
            LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items = RainGlassPreset.entries, key = { it.name }) { preset ->
                    FilterChip(
                        selected = rainPreset == preset,
                        onClick = { applyRainPreset(preset); emitLiveEffects() },
                        label = { Text(preset.name.replace('_', ' ')) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (blurOption in RainBlurType.entries) {
                    FilterChip(
                        selected = rainBlurType == blurOption,
                        onClick = { rainBlurType = blurOption; emitLiveEffects() },
                        label = { Text(if (blurOption == RainBlurType.GLASS) "Glass Blur" else "Gaussian Blur") },
                    )
                }
            }
            LabeledSlider("Density", "${(rainDensity * 100).roundToInt()}%", rainDensity, 0f..1f, onValueChangeFinished = { emitLiveEffects() }) { rainDensity = it }
            LabeledSlider("Drop Size", "${(rainDropSize * 100).roundToInt()}%", rainDropSize, 0.5f..2.0f, onValueChangeFinished = { emitLiveEffects() }) { rainDropSize = it }
            LabeledSlider("Fall Speed", "${(rainFallSpeed * 100).roundToInt()}%", rainFallSpeed, 0f..2.5f, onValueChangeFinished = { emitLiveEffects() }) { rainFallSpeed = it }
            LabeledSlider("Refraction", "${(rainRefraction * 100).roundToInt()}%", rainRefraction, 0f..1.5f, onValueChangeFinished = { emitLiveEffects() }) { rainRefraction = it }
            LabeledSlider(
                "Blur",
                String.format(Locale.US, "%.2f", rainFogBlur),
                rainFogBlur,
                0f..2.0f,
                onValueChangeFinished = { emitLiveEffects() },
            ) { rainFogBlur = it }
            LabeledSlider("Gloss", "${(rainGloss * 100).roundToInt()}%", rainGloss, 0f..1.5f, onValueChangeFinished = { emitLiveEffects() }) { rainGloss = it }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Glow (Bloom)", style = MaterialTheme.typography.titleSmall)
            Switch(checked = glowEnabled, onCheckedChange = { glowEnabled = it; emitLiveEffects() })
        }

        if (glowEnabled) {
            val glowPresets = remember {
                listOf(
                    "White" to 0xFFFFFFFF.toInt(),
                    "Cyan" to 0xFF38BDF8.toInt(),
                    "Pink" to 0xFFF472B6.toInt(),
                    "Gold" to 0xFFFBBF24.toInt(),
                    "Violet" to 0xFFA78BFA.toInt(),
                    "Red" to 0xFFFB7185.toInt(),
                )
            }
            LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items = glowPresets, key = { it.first }) { (label, argb) ->
                    FilterChip(
                        selected = glowColorArgb == argb,
                        onClick = { glowColorArgb = argb; emitLiveEffects() },
                        label = { Text(label) },
                    )
                }
            }
            LabeledSlider(
                "Threshold",
                String.format(Locale.US, "%.2f", glowThreshold),
                glowThreshold,
                0f..1.0f,
                onValueChangeFinished = { emitLiveEffects() },
            ) { glowThreshold = it }
            LabeledSlider(
                "Scattering",
                String.format(Locale.US, "%.1f", glowScattering),
                glowScattering,
                0f..15.0f,
                onValueChangeFinished = { emitLiveEffects() },
            ) { glowScattering = it }
            LabeledSlider(
                "Intensity",
                String.format(Locale.US, "%.1f", glowIntensity),
                glowIntensity,
                0f..100.0f,
                onValueChangeFinished = { emitLiveEffects() },
            ) { glowIntensity = it }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("4-Point CornerPin (Perspective)", style = MaterialTheme.typography.titleSmall)
            Switch(checked = cpEnabled, onCheckedChange = { cpEnabled = it; emitLiveEffects() })
        }

        if (cpEnabled) {
            val cpPresets = remember {
                listOf(
                    "Flat" to CornerPinConfig(enabled = true),
                    "Billboard L" to CornerPinConfig.BILLBOARD_LEFT,
                    "Billboard R" to CornerPinConfig.BILLBOARD_RIGHT,
                    "Tilt Up" to CornerPinConfig.TILT_UP,
                    "Tilt Down" to CornerPinConfig.TILT_DOWN,
                    "Screen" to CornerPinConfig.SCREEN_MOCKUP,
                )
            }
            LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items = cpPresets, key = { it.first }) { (label, preset) ->
                    val isSelected = kotlin.math.abs(cpTlX - preset.topLeftX) < 0.01f &&
                        kotlin.math.abs(cpTlY - preset.topLeftY) < 0.01f &&
                        kotlin.math.abs(cpTrX - preset.topRightX) < 0.01f &&
                        kotlin.math.abs(cpTrY - preset.topRightY) < 0.01f &&
                        kotlin.math.abs(cpBlX - preset.bottomLeftX) < 0.01f &&
                        kotlin.math.abs(cpBlY - preset.bottomLeftY) < 0.01f &&
                        kotlin.math.abs(cpBrX - preset.bottomRightX) < 0.01f &&
                        kotlin.math.abs(cpBrY - preset.bottomRightY) < 0.01f
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            cpTlX = preset.topLeftX; cpTlY = preset.topLeftY
                            cpTrX = preset.topRightX; cpTrY = preset.topRightY
                            cpBlX = preset.bottomLeftX; cpBlY = preset.bottomLeftY
                            cpBrX = preset.bottomRightX; cpBrY = preset.bottomRightY
                            cpFeather = preset.edgeFeather
                            emitLiveEffects()
                        },
                        label = { Text(label) },
                    )
                }
            }
            val cpIsConvex = CornerPinMath.isConvexQuad(cpTlX, cpTlY, cpTrX, cpTrY, cpBlX, cpBlY, cpBrX, cpBrY)
            val cpPrimary = if (cpIsConvex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            val cpTertiary = MaterialTheme.colorScheme.tertiary
            val cpGrid = MaterialTheme.colorScheme.outlineVariant
            val cpBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
            val cpDensity = LocalDensity.current
            val cpPadPx = with(cpDensity) { 14.dp.toPx() }
            val cpHitRadiusPx = with(cpDensity) { 28.dp.toPx() }
            val latestTlX by rememberUpdatedState(cpTlX)
            val latestTlY by rememberUpdatedState(cpTlY)
            val latestTrX by rememberUpdatedState(cpTrX)
            val latestTrY by rememberUpdatedState(cpTrY)
            val latestBlX by rememberUpdatedState(cpBlX)
            val latestBlY by rememberUpdatedState(cpBlY)
            val latestBrX by rememberUpdatedState(cpBrX)
            val latestBrY by rememberUpdatedState(cpBrY)
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(156.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(cpBg)
                    .pointerInput(clip.id, cpPadPx, cpHitRadiusPx) {
                        val pad = cpPadPx
                        detectDragGestures(
                            onDragStart = { start ->
                                val pw = (size.width - pad * 2f).coerceAtLeast(1f)
                                val ph = (size.height - pad * 2f).coerceAtLeast(1f)
                                val pts = listOf(
                                    Offset(pad + latestTlX * pw, pad + latestTlY * ph),
                                    Offset(pad + latestTrX * pw, pad + latestTrY * ph),
                                    Offset(pad + latestBlX * pw, pad + latestBlY * ph),
                                    Offset(pad + latestBrX * pw, pad + latestBrY * ph),
                                )
                                var bestIdx = -1
                                var bestDist = cpHitRadiusPx
                                pts.forEachIndexed { idx, pt ->
                                    val d = (pt - start).getDistance()
                                    if (d < bestDist) {
                                        bestDist = d
                                        bestIdx = idx
                                    }
                                }
                                activeCornerIdx = bestIdx
                            },
                            onDragEnd = { activeCornerIdx = -1 },
                            onDragCancel = { activeCornerIdx = -1 },
                            onDrag = { change, dragAmount ->
                                val idx = activeCornerIdx
                                if (idx >= 0) {
                                    change.consume()
                                    val pw = (size.width - pad * 2f).coerceAtLeast(1f)
                                    val ph = (size.height - pad * 2f).coerceAtLeast(1f)
                                    val dx = dragAmount.x / pw
                                    val dy = dragAmount.y / ph
                                    when (idx) {
                                        0 -> {
                                            cpTlX = (cpTlX + dx).coerceIn(0f, 0.85f)
                                            cpTlY = (cpTlY + dy).coerceIn(0f, 0.85f)
                                        }
                                        1 -> {
                                            cpTrX = (cpTrX + dx).coerceIn(0.15f, 1f)
                                            cpTrY = (cpTrY + dy).coerceIn(0f, 0.85f)
                                        }
                                        2 -> {
                                            cpBlX = (cpBlX + dx).coerceIn(0f, 0.85f)
                                            cpBlY = (cpBlY + dy).coerceIn(0.15f, 1f)
                                        }
                                        3 -> {
                                            cpBrX = (cpBrX + dx).coerceIn(0.15f, 1f)
                                            cpBrY = (cpBrY + dy).coerceIn(0.15f, 1f)
                                        }
                                    }
                                }
                            },
                        )
                    },
            ) {
                val pad = cpPadPx
                val pw = (size.width - pad * 2f).coerceAtLeast(1f)
                val ph = (size.height - pad * 2f).coerceAtLeast(1f)
                fun pt(nx: Float, ny: Float): Offset = Offset(pad + nx * pw, pad + ny * ph)
                // Reference frame border
                drawRect(
                    color = cpGrid,
                    topLeft = Offset(pad, pad),
                    size = androidx.compose.ui.geometry.Size(pw, ph),
                    style = Stroke(width = 1.5f),
                )
                val pTl = pt(cpTlX, cpTlY)
                val pTr = pt(cpTrX, cpTrY)
                val pBr = pt(cpBrX, cpBrY)
                val pBl = pt(cpBlX, cpBlY)
                val quadPath = Path().apply {
                    moveTo(pTl.x, pTl.y)
                    lineTo(pTr.x, pTr.y)
                    lineTo(pBr.x, pBr.y)
                    lineTo(pBl.x, pBl.y)
                    close()
                }
                drawPath(path = quadPath, color = cpPrimary.copy(alpha = 0.20f))
                drawPath(path = quadPath, color = cpPrimary, style = Stroke(width = 3f, cap = StrokeCap.Round))
                listOf(pTl, pTr, pBl, pBr).forEachIndexed { idx, center ->
                    if (activeCornerIdx == idx) {
                        drawCircle(cpTertiary.copy(alpha = 0.30f), radius = 18f, center = center)
                    }
                    drawCircle(cpTertiary, radius = 9f, center = center)
                }
            }
            Text(
                text = if (cpIsConvex) {
                    "Drag any of the 4 corner handles to warp perspective."
                } else {
                    "Corners must form a convex quad (currently falling back to flat)."
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (cpIsConvex) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            )
            LabeledSlider(
                label = "Edge Feather",
                valueText = "${(cpFeather * 1000f).roundToInt()}",
                value = cpFeather,
                range = 0f..CornerPinConfig.MAX_FEATHER,
                onValueChangeFinished = { emitLiveEffects() },
            ) { cpFeather = it }
        }

                    }
                }
                ClipEffectsTab.TRANSITIONS -> {
        Text("Transition In", style = MaterialTheme.typography.labelMedium)
        LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items = ClipTransition.entries, key = { "in_${it.name}" }) { trans ->
                EditorThumbnailCard(
                    spec = EditorThumbnailCatalog.forTransition(trans, formatTransitionLabel(trans)),
                    selected = transitionIn == trans,
                    onClick = {
                        transitionIn = trans
                        fadeInMs = when (trans) {
                            ClipTransition.NONE -> 0f
                            ClipTransition.MORPH_CUT -> if (fadeInMs > 0f) {
                                fadeInMs.coerceIn(
                                    ClipVisualEffects.MIN_MORPH_CUT_MS.toFloat(),
                                    ClipVisualEffects.MAX_MORPH_CUT_MS.toFloat(),
                                )
                            } else {
                                ClipVisualEffects.DEFAULT_MORPH_CUT_MS.toFloat()
                            }
                            else -> if (fadeInMs <= 0f) {
                                ClipVisualEffects.DEFAULT_FADE_MS.toFloat()
                            } else {
                                fadeInMs.coerceIn(
                                    ClipVisualEffects.MIN_FADE_MS.toFloat(),
                                    ClipVisualEffects.MAX_FADE_MS.toFloat(),
                                )
                            }
                        }
                        emitLiveEffects()
                    },
                )
            }
        }
        if (transitionIn != ClipTransition.NONE) {
            val minMs = if (transitionIn == ClipTransition.MORPH_CUT) ClipVisualEffects.MIN_MORPH_CUT_MS else ClipVisualEffects.MIN_FADE_MS
            val maxMs = if (transitionIn == ClipTransition.MORPH_CUT) ClipVisualEffects.MAX_MORPH_CUT_MS else ClipVisualEffects.MAX_FADE_MS
            val clampedInMs = fadeInMs.coerceIn(minMs.toFloat(), maxMs.toFloat())
            if (transitionIn == ClipTransition.MORPH_CUT) {
                Text(
                    text = "Seamless optical-flow warp + smooth audio seam at the cut.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LabeledSlider(
                label = "In Duration",
                valueText = "${clampedInMs.roundToInt()} ms",
                value = clampedInMs,
                range = minMs.toFloat()..maxMs.toFloat(),
                onValueChangeFinished = { emitLiveEffects() },
            ) { fadeInMs = it }
        }

        Text("Transition Out", style = MaterialTheme.typography.labelMedium)
        LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items = ClipTransition.entries, key = { "out_${it.name}" }) { trans ->
                EditorThumbnailCard(
                    spec = EditorThumbnailCatalog.forTransition(trans, formatTransitionLabel(trans)),
                    selected = transitionOut == trans,
                    onClick = {
                        transitionOut = trans
                        fadeOutMs = when (trans) {
                            ClipTransition.NONE -> 0f
                            ClipTransition.MORPH_CUT -> if (fadeOutMs > 0f) {
                                fadeOutMs.coerceIn(
                                    ClipVisualEffects.MIN_MORPH_CUT_MS.toFloat(),
                                    ClipVisualEffects.MAX_MORPH_CUT_MS.toFloat(),
                                )
                            } else {
                                ClipVisualEffects.DEFAULT_MORPH_CUT_MS.toFloat()
                            }
                            else -> if (fadeOutMs <= 0f) {
                                ClipVisualEffects.DEFAULT_FADE_MS.toFloat()
                            } else {
                                fadeOutMs.coerceIn(
                                    ClipVisualEffects.MIN_FADE_MS.toFloat(),
                                    ClipVisualEffects.MAX_FADE_MS.toFloat(),
                                )
                            }
                        }
                        emitLiveEffects()
                    },
                )
            }
        }
        if (transitionOut != ClipTransition.NONE) {
            val minMs = if (transitionOut == ClipTransition.MORPH_CUT) ClipVisualEffects.MIN_MORPH_CUT_MS else ClipVisualEffects.MIN_FADE_MS
            val maxMs = if (transitionOut == ClipTransition.MORPH_CUT) ClipVisualEffects.MAX_MORPH_CUT_MS else ClipVisualEffects.MAX_FADE_MS
            val clampedOutMs = fadeOutMs.coerceIn(minMs.toFloat(), maxMs.toFloat())
            if (transitionOut == ClipTransition.MORPH_CUT) {
                Text(
                    text = "Seamless optical-flow warp + smooth audio seam at the cut.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LabeledSlider(
                label = "Out Duration",
                valueText = "${clampedOutMs.roundToInt()} ms",
                value = clampedOutMs,
                range = minMs.toFloat()..maxMs.toFloat(),
                onValueChangeFinished = { emitLiveEffects() },
            ) { fadeOutMs = it }
        }

                }
            }
        }

        // Pinned Footer (Reset All / Apply to All / Apply)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                onClick = {
                    val defaultRain = RainGlassConfig()
                    val defaultGlow = GlowConfig()
                    filter = VideoFilterPreset.NONE
                    lookIntensity = 1f
                    customLutId = ""
                    customLutName = ""
                    customLutIntensity = 1f
                    brightness = 0f
                    contrast = 0f
                    highlights = 0f
                    shadows = 0f
                    saturation = 0f
                    warmth = 0f
                    tint = 0f
                    vignette = 0f
                    sharpen = 0f
                    filmGrain = 0f
                    halation = 0f
                    halftone = 0f
                    flowWarp = 0f
                    flowAura = 0f
                    selectiveHueStrength = 0f
                    selectiveHueTarget = 0f
                    crtRetro = 0f
                    slitScan = 0f
                    transitionIn = ClipTransition.NONE
                    fadeInMs = 0f
                    transitionOut = ClipTransition.NONE
                    fadeOutMs = 0f
                    rainEnabled = defaultRain.enabled
                    rainPreset = defaultRain.preset
                    rainDensity = defaultRain.density
                    rainDropSize = defaultRain.dropSize
                    rainFallSpeed = defaultRain.fallSpeed
                    rainRefraction = defaultRain.refraction
                    rainFogBlur = defaultRain.fogBlur
                    rainGloss = defaultRain.gloss
                    rainBlurType = defaultRain.blurType
                    glowEnabled = defaultGlow.enabled
                    glowScattering = defaultGlow.scattering
                    glowThreshold = defaultGlow.threshold
                    glowIntensity = defaultGlow.intensity
                    glowColorArgb = defaultGlow.glowColorArgb
                    blurIntensity = 0f
                    cpEnabled = false
                    cpTlX = 0f; cpTlY = 0f; cpTrX = 1f; cpTrY = 0f
                    cpBlX = 0f; cpBlY = 1f; cpBrX = 1f; cpBrY = 1f
                    cpFeather = 0f
                    activeCornerIdx = -1
                    val defaultDepth = DepthBlurConfig()
                    depthBlurEnabled = defaultDepth.enabled
                    depthBlurStrength = defaultDepth.blurStrength
                    depthFocalDepth = defaultDepth.focalDepth
                    depthFocusRange = defaultDepth.focusRange
                    depthParallaxStrength = defaultDepth.parallaxStrength
                    depthParallaxSpeed = defaultDepth.parallaxSpeed
                    depthInvertFocus = defaultDepth.invertFocus
                    emitLiveEffects()
                },
            ) {
                Text("Reset All")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onEvent(EditorEvent.ApplyClipEffectsToAll(buildEffects())) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Apply to All")
            }
            Button(
                onClick = { onEvent(EditorEvent.ApplyClipEffects(buildEffects())) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Apply")
            }
        }

        }
    }
}
