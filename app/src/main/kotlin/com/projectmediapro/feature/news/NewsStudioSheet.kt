package com.projectmediapro.feature.news

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.projectmediapro.core.designsystem.theme.MediaProTimecodeStyle
import com.projectmediapro.core.model.NewsOverlayLayout
import com.projectmediapro.app.editor.EditorThumbnailCard
import com.projectmediapro.app.editor.EditorThumbnailCatalog
import com.projectmediapro.app.editor.horizontalEdgeFade
import com.projectmediapro.core.model.NewsBrandPreset
import com.projectmediapro.core.model.NewsCalloutMode
import com.projectmediapro.core.model.NewsClockMode
import com.projectmediapro.core.model.NewsContentConfig
import com.projectmediapro.core.model.NewsCorner
import com.projectmediapro.core.model.NewsMotionConfig
import com.projectmediapro.core.model.NewsMotionStyle
import com.projectmediapro.core.model.NewsOverlayItem
import com.projectmediapro.core.model.NewsPackagePreset
import com.projectmediapro.core.model.NewsStyleConfig
import com.projectmediapro.core.model.NewsTemplateId
import com.projectmediapro.core.model.NewsThemeVariant
import com.projectmediapro.core.model.TickerItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

private enum class NewsStudioTab(val label: String) {
    TEMPLATES("Templates"),
    EDIT("Edit & Style"),
    LAYERS("Layers"),
}

private enum class NewsCategoryFilter(val label: String) {
    ALL("All (15)"),
    BREAKING("Breaking"),
    EDITORIAL("Editorial"),
    DATA_LIVE("Data & Live"),
    HUD_FX("HUD & FX"),
}

/**
 * Rebuilt Broadcast News Studio modal sheet:
 * - Pinned live animated broadcast preview stage (leaf-isolated 15 Hz ticker so text fields & sliders
 *   never recompose on animation frames, replaying entrance & highlight sweeps on template switch).
 * - 3 clean studio tabs: Templates (15 categorized cards), Edit & Style (brand presets, motion,
 *   contextual controls, timing), and Active Layers (tap-to-seek, edit, duplicate, delete).
 * - Preserves all unexposed [NewsContentConfig] / [NewsMotionConfig] fields on edit.
 */
@Composable
fun NewsStudioSheet(
    overlays: List<NewsOverlayItem>,
    playheadFlow: StateFlow<Long>,
    onAddOverlay: (NewsOverlayItem) -> Unit,
    onAddOverlayBatch: (List<NewsOverlayItem>) -> Unit = {},
    onUpdateOverlay: (NewsOverlayItem) -> Unit,
    onRemoveOverlay: (String) -> Unit,
    onApplyBrandToAll: (NewsBrandPreset) -> Unit,
    onSeekTo: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var activeTab by remember { mutableStateOf(NewsStudioTab.TEMPLATES) }
    var category by remember { mutableStateOf(NewsCategoryFilter.ALL) }
    var editingBase by remember { mutableStateOf<NewsOverlayItem?>(null) }
    // Stable id for the in-progress NEW graphic (base == null): without it every buildDraftItem()
    // call mints a fresh UUID per keystroke, and the deterministic-noise seed derived from
    // item.id.hashCode() makes deckle/torn/grease-pencil edges visibly "boil" while typing.
    var draftId by remember { mutableStateOf(UUID.randomUUID().toString()) }

    var templateId by remember { mutableStateOf(NewsTemplateId.BREAKING_DESK_16_9) }
    var headline by remember { mutableStateOf(defaultHeadlineFor(NewsTemplateId.BREAKING_DESK_16_9)) }
    var subline by remember { mutableStateOf(defaultSublineFor(NewsTemplateId.BREAKING_DESK_16_9)) }
    var badgeLabel by remember { mutableStateOf(defaultBadgeFor(NewsTemplateId.BREAKING_DESK_16_9)) }
    var tickerText by remember { mutableStateOf("WIRE DISPATCH  ///  VERIFIED FIELD REPORT  ///  LIVE SIGNAL") }
    var locationLabel by remember { mutableStateOf("STUDIO DESK") }
    var yearTag by remember { mutableStateOf("2026") }
    var archiveScanlines by remember { mutableStateOf(true) }
    var dualBoxLeftLabel by remember { mutableStateOf("ANCHOR") }
    var dualBoxRightLabel by remember { mutableStateOf("LIVE FEED") }
    var sidebarHeadline by remember { mutableStateOf("Regional dispatch updates and live field telemetry.") }
    var theme by remember { mutableStateOf(NewsOverlayItem.defaultThemeFor(NewsTemplateId.BREAKING_DESK_16_9)) }
    var styleConfig by remember { mutableStateOf(NewsStyleConfig()) }
    var motionStyle by remember { mutableStateOf(NewsMotionStyle.SLIDE) }
    var corner by remember { mutableStateOf(NewsCorner.TOP_LEFT) }
    var calloutMode by remember { mutableStateOf(NewsCalloutMode.CIRCLE) }
    var clockMode by remember { mutableStateOf(NewsClockMode.SYSTEM_TIME) }
    var customClockStartMinutes by remember { mutableIntStateOf(540) }
    var showLiveDot by remember { mutableStateOf(true) }
    var anchorX by remember { mutableFloatStateOf(0.5f) }
    var anchorY by remember { mutableFloatStateOf(0.5f) }
    var calloutScale by remember { mutableFloatStateOf(1.0f) }
    var strokeWidthDp by remember { mutableFloatStateOf(5.0f) }
    var startMs by remember { mutableLongStateOf(playheadFlow.value.coerceAtLeast(0L)) }
    var durationMs by remember { mutableLongStateOf(NewsOverlayItem.defaultDurationMsFor(NewsTemplateId.BREAKING_DESK_16_9)) }
    var previewPortrait by remember { mutableStateOf(false) }

    fun buildDraftItem(overrideStartMs: Long? = null, snapshotClock: Boolean = false): NewsOverlayItem {
        val base = editingBase
        val baseContent = base?.content ?: NewsContentConfig()
        val baseMotion = base?.motion ?: NewsMotionConfig()
        val minDur = if (templateId == NewsTemplateId.STINGER_WIPE) NewsOverlayItem.STINGER_MIN_DURATION_MS else NewsOverlayItem.MIN_DURATION_MS
        val maxDur = if (templateId == NewsTemplateId.STINGER_WIPE) NewsOverlayItem.STINGER_MAX_DURATION_MS else NewsOverlayItem.MAX_DURATION_MS
        val snappedMinutes = if (snapshotClock && clockMode == NewsClockMode.SYSTEM_TIME && baseContent.systemClockStartMinutes < 0) {
            val cal = Calendar.getInstance()
            cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        } else {
            baseContent.systemClockStartMinutes
        }
        val effectiveTickerItems = if (base != null && tickerText != base.tickerText) {
            tickerText.split("///").map { it.trim() }.filter { it.isNotEmpty() }.map { TickerItem(text = it) }
        } else {
            baseContent.tickerItems
        }
        return NewsOverlayItem(
            id = base?.id ?: draftId,
            templateId = templateId,
            headline = headline.ifBlank { defaultHeadlineFor(templateId) },
            subline = subline,
            badgeLabel = badgeLabel,
            tickerText = tickerText,
            theme = theme,
            startTimeMs = (overrideStartMs ?: startMs).coerceAtLeast(0L),
            durationMs = durationMs.coerceIn(minDur, maxDur),
            content = baseContent.copy(
                locationLabel = locationLabel,
                yearTag = yearTag,
                calloutMode = calloutMode,
                clockMode = clockMode,
                customClockStartMinutes = customClockStartMinutes,
                systemClockStartMinutes = snappedMinutes,
                tickerItems = effectiveTickerItems,
                showLiveDot = showLiveDot,
                archiveScanlines = archiveScanlines,
                dualBoxLeftLabel = dualBoxLeftLabel,
                dualBoxRightLabel = dualBoxRightLabel,
                sidebarHeadline = sidebarHeadline,
            ),
            style = styleConfig.copy(strokeWidthDp = strokeWidthDp),
            motion = baseMotion.copy(
                inOutStyle = motionStyle,
                corner = corner,
                anchorX = anchorX,
                anchorY = anchorY,
                scale = calloutScale,
            ),
        )
    }

    fun loadForEdit(item: NewsOverlayItem) {
        editingBase = item
        templateId = item.templateId
        headline = item.headline
        subline = item.subline
        badgeLabel = item.badgeLabel
        tickerText = item.tickerText
        locationLabel = item.content.locationLabel
        yearTag = item.content.yearTag
        archiveScanlines = item.content.archiveScanlines
        dualBoxLeftLabel = item.content.dualBoxLeftLabel
        dualBoxRightLabel = item.content.dualBoxRightLabel
        sidebarHeadline = item.content.sidebarHeadline
        theme = item.theme
        styleConfig = item.style
        motionStyle = item.motion.inOutStyle
        corner = item.motion.corner
        calloutMode = item.content.calloutMode
        clockMode = item.content.clockMode
        customClockStartMinutes = item.content.customClockStartMinutes
        showLiveDot = item.content.showLiveDot
        anchorX = item.motion.anchorX
        anchorY = item.motion.anchorY
        calloutScale = item.motion.scale
        strokeWidthDp = item.style.strokeWidthDp
        startMs = item.startTimeMs
        durationMs = item.durationMs
        activeTab = NewsStudioTab.EDIT
    }

    fun selectTemplate(next: NewsTemplateId) {
        templateId = next
        if (editingBase == null) {
            theme = NewsOverlayItem.defaultThemeFor(next)
            styleConfig = styleConfig.copy(useCustomColors = false)
            durationMs = NewsOverlayItem.defaultDurationMsFor(next)
            headline = defaultHeadlineFor(next)
            subline = defaultSublineFor(next)
            badgeLabel = defaultBadgeFor(next)
        } else if (next == NewsTemplateId.STINGER_WIPE) {
            durationMs = durationMs.coerceIn(NewsOverlayItem.STINGER_MIN_DURATION_MS, NewsOverlayItem.STINGER_MAX_DURATION_MS)
        }
    }

    val draftItem = buildDraftItem()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. Pinned Header Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (editingBase != null) "Edit News Graphic" else "Broadcast News Studio",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }

        // 2. Pinned Leaf-Isolated Live Broadcast Stage Preview (never recomposes form controls)
        NewsLivePreviewStage(
            draftItem = draftItem,
            previewPortrait = previewPortrait,
            onTogglePortrait = { previewPortrait = !previewPortrait },
        )

        // 3. Pinned 3-Tab Switcher (TabRow prevents 'Templat…' / 'Edit & St…' chip ellipsis on 360dp)
        TabRow(
            selectedTabIndex = activeTab.ordinal,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.primary,
            modifier = Modifier.fillMaxWidth(),
        ) {
            for (tab in NewsStudioTab.entries) {
                val label = if (tab == NewsStudioTab.LAYERS && overlays.isNotEmpty()) {
                    "${tab.label} (${overlays.size})"
                } else {
                    tab.label
                }
                Tab(
                    selected = activeTab == tab,
                    onClick = { activeTab = tab },
                    text = {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 2,
                        )
                    },
                )
            }
        }

        // 4. Scrollable Tab Body (keeps preview & primary CTA pinned)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (activeTab) {
                NewsStudioTab.TEMPLATES -> {
                    Text(
                        text = "Broadcast Packages (One-Tap Stack)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().horizontalEdgeFade(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(items = NewsPackagePreset.entries, key = { it.name }) { pkg ->
                            EditorThumbnailCard(
                                spec = EditorThumbnailCatalog.forNewsPackage(pkg),
                                selected = false,
                                onClick = {
                                    val nowMs = playheadFlow.value.coerceAtLeast(0L)
                                    val batch = pkg.buildOverlays(
                                        startTimeMs = nowMs,
                                        durationMs = durationMs.coerceIn(
                                            NewsOverlayItem.MIN_DURATION_MS,
                                            NewsOverlayItem.MAX_DURATION_MS,
                                        ),
                                        idProvider = { UUID.randomUUID().toString() },
                                    )
                                    // Pin SYSTEM_TIME clocks at creation (same policy as the manual
                                    // Add/Save path): an unpinned clock anchors to the renderer's
                                    // construction moment, which differs between the editor-open
                                    // preview and the export-start compositor.
                                    val nowMinutes = Calendar.getInstance().let { cal ->
                                        cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
                                    }
                                    val pinnedBatch = batch.map { item ->
                                        if (item.content.clockMode == NewsClockMode.SYSTEM_TIME && item.content.systemClockStartMinutes < 0) {
                                            item.copy(content = item.content.copy(systemClockStartMinutes = nowMinutes))
                                        } else {
                                            item
                                        }
                                    }
                                    onAddOverlayBatch(pinnedBatch)
                                    activeTab = NewsStudioTab.LAYERS
                                },
                                modifier = Modifier.width(124.dp),
                            )
                        }
                    }

                    Text(
                        text = "Single Graphics",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LazyRow(modifier = Modifier.fillMaxWidth().horizontalEdgeFade(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(items = NewsCategoryFilter.entries, key = { it.name }) { cat ->
                            FilterChip(
                                selected = category == cat,
                                onClick = { category = cat },
                                label = { Text(cat.label) },
                            )
                        }
                    }

                    val filtered = remember(category) {
                        NewsTemplateId.entries.filter { matchesCategory(it, category) }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (pair in filtered.chunked(2)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                for (tpl in pair) {
                                    NewsTemplateCard(
                                        templateId = tpl,
                                        selected = templateId == tpl,
                                        onClick = { selectTemplate(tpl) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (pair.size == 1) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }

                NewsStudioTab.EDIT -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Brand Presets", style = MaterialTheme.typography.labelMedium)
                        if (overlays.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    val matching = NewsBrandPreset.BUILT_IN_PRESETS.firstOrNull {
                                        it.themeVariant == theme &&
                                            it.primaryColorArgb == styleConfig.primaryColorArgb &&
                                            it.secondaryColorArgb == styleConfig.secondaryColorArgb &&
                                            it.textColorArgb == styleConfig.textColorArgb &&
                                            it.highlightColorArgb == styleConfig.highlightColorArgb
                                    } ?: NewsBrandPreset(
                                        id = "active_custom_brand",
                                        name = "Active Brand",
                                        primaryColorArgb = styleConfig.primaryColorArgb,
                                        secondaryColorArgb = styleConfig.secondaryColorArgb,
                                        textColorArgb = styleConfig.textColorArgb,
                                        highlightColorArgb = styleConfig.highlightColorArgb,
                                        fontScale = styleConfig.fontScale,
                                        cornerRadiusDp = styleConfig.cornerRadiusDp,
                                        themeVariant = theme,
                                    )
                                    onApplyBrandToAll(matching)
                                },
                            ) {
                                Text("Apply to All")
                            }
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(items = NewsBrandPreset.BUILT_IN_PRESETS, key = { it.id }) { preset ->
                            FilterChip(
                                selected = theme == preset.themeVariant &&
                                    styleConfig.useCustomColors &&
                                    styleConfig.primaryColorArgb == preset.primaryColorArgb &&
                                    styleConfig.secondaryColorArgb == preset.secondaryColorArgb &&
                                    styleConfig.textColorArgb == preset.textColorArgb &&
                                    styleConfig.highlightColorArgb == preset.highlightColorArgb,
                                onClick = {
                                    theme = preset.themeVariant
                                    styleConfig = styleConfig.copy(
                                        primaryColorArgb = preset.primaryColorArgb,
                                        secondaryColorArgb = preset.secondaryColorArgb,
                                        textColorArgb = preset.textColorArgb,
                                        highlightColorArgb = preset.highlightColorArgb,
                                        useCustomColors = true,
                                    )
                                },
                                label = { Text(preset.name) },
                            )
                        }
                    }

                    OutlinedTextField(
                        value = headline,
                        onValueChange = { headline = it },
                        label = { Text("Headline / Primary Text") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 2,
                    )
                    OutlinedTextField(
                        value = subline,
                        onValueChange = { subline = it },
                        label = { Text("Subline / Source / Role") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 2,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = badgeLabel,
                            onValueChange = { badgeLabel = it },
                            label = { Text("Badge") },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                        OutlinedTextField(
                            value = locationLabel,
                            onValueChange = { locationLabel = it },
                            label = { Text("Location") },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                    }

                    if (templateId == NewsTemplateId.BREAKING_DESK_16_9 || templateId == NewsTemplateId.DATA_TICKER_DESK) {
                        OutlinedTextField(
                            value = tickerText,
                            onValueChange = { tickerText = it },
                            label = { Text("Scrolling Ticker Text") },
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 2,
                        )
                    }
                    if (templateId == NewsTemplateId.SOURCE_ARCHIVE_HUD ||
                        templateId == NewsTemplateId.TIMELINE_SCRUBBER ||
                        templateId == NewsTemplateId.ARTICLE_PUSH_IN_25D
                    ) {
                        OutlinedTextField(
                            value = yearTag,
                            onValueChange = { yearTag = it },
                            label = { Text("Year / Date Tag") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                    }
                    if (templateId == NewsTemplateId.DUAL_BOX_SPLIT) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = dualBoxLeftLabel,
                                onValueChange = { dualBoxLeftLabel = it },
                                label = { Text("Left Feed") },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                            )
                            OutlinedTextField(
                                value = dualBoxRightLabel,
                                onValueChange = { dualBoxRightLabel = it },
                                label = { Text("Right Feed") },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                            )
                        }
                    }
                    if (templateId == NewsTemplateId.L_BAR_STUDIO_FRAME) {
                        OutlinedTextField(
                            value = sidebarHeadline,
                            onValueChange = { sidebarHeadline = it },
                            label = { Text("Sidebar Brief") },
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 2,
                        )
                    }

                    if (templateId != NewsTemplateId.STINGER_WIPE && templateId != NewsTemplateId.CALLOUT_ANNOTATOR) {
                        Text("Motion Style", style = MaterialTheme.typography.labelMedium)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(items = NewsMotionStyle.entries, key = { it.name }) { m ->
                                FilterChip(
                                    selected = motionStyle == m,
                                    onClick = { motionStyle = m },
                                    label = { Text(m.name) },
                                )
                            }
                        }
                    }

                    if (templateId == NewsTemplateId.LIVE_BUG_CLOCK || templateId == NewsTemplateId.OTS_TOPIC_CARD) {
                        Text("Corner Position", style = MaterialTheme.typography.labelMedium)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(items = NewsCorner.entries, key = { it.name }) { c ->
                                FilterChip(
                                    selected = corner == c,
                                    onClick = { corner = c },
                                    label = { Text(c.name.replace('_', ' ')) },
                                )
                            }
                        }
                    }
                    if (templateId == NewsTemplateId.CALLOUT_ANNOTATOR) {
                        Text("Callout Mode", style = MaterialTheme.typography.labelMedium)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(items = NewsCalloutMode.entries, key = { it.name }) { mode ->
                                FilterChip(
                                    selected = calloutMode == mode,
                                    onClick = { calloutMode = mode },
                                    label = { Text(mode.name.replace('_', ' ')) },
                                )
                            }
                        }
                        NewsSliderRow(
                            label = "Target X",
                            valueText = "${(anchorX * 100f).roundToInt()}%",
                            value = anchorX.coerceIn(0.14f, 0.86f),
                            range = 0.14f..0.86f,
                            onValueChange = { anchorX = it },
                        )
                        NewsSliderRow(
                            label = "Target Y",
                            valueText = "${(anchorY * 100f).roundToInt()}%",
                            value = anchorY.coerceIn(0.14f, 0.86f),
                            range = 0.14f..0.86f,
                            onValueChange = { anchorY = it },
                        )
                        NewsSliderRow(
                            label = "Callout Size",
                            valueText = "${(calloutScale * 100f).roundToInt()}%",
                            value = calloutScale,
                            range = 0.5f..2.0f,
                            onValueChange = { calloutScale = it },
                        )
                        NewsSliderRow(
                            label = "Stroke Width",
                            valueText = String.format(Locale.US, "%.1f dp", strokeWidthDp),
                            value = strokeWidthDp,
                            range = 2f..12f,
                            onValueChange = { strokeWidthDp = it },
                        )
                    }
                    if (templateId == NewsTemplateId.LIVE_BUG_CLOCK || templateId == NewsTemplateId.L_BAR_STUDIO_FRAME) {
                        Text("Clock Mode", style = MaterialTheme.typography.labelMedium)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(items = NewsClockMode.entries, key = { it.name }) { mode ->
                                FilterChip(
                                    selected = clockMode == mode,
                                    onClick = { clockMode = mode },
                                    label = { Text(mode.name.replace('_', ' ')) },
                                )
                            }
                        }
                        if (clockMode == NewsClockMode.CUSTOM_START) {
                            val hh = (customClockStartMinutes / 60).coerceIn(0, 23)
                            val mm = (customClockStartMinutes % 60).coerceIn(0, 59)
                            NewsSliderRow(
                                label = "Custom Start Time",
                                valueText = String.format(Locale.US, "%02d:%02d", hh, mm),
                                value = customClockStartMinutes.toFloat(),
                                range = 0f..1439f,
                                onValueChange = { customClockStartMinutes = it.roundToInt().coerceIn(0, 1439) },
                            )
                        }
                    }
                    if (templateId == NewsTemplateId.LIVE_BUG_CLOCK || templateId == NewsTemplateId.BREAKING_DESK_16_9) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Pulsing Tally Lamp", style = MaterialTheme.typography.bodyMedium)
                            Switch(checked = showLiveDot, onCheckedChange = { showLiveDot = it })
                        }
                    }
                    if (templateId == NewsTemplateId.SOURCE_ARCHIVE_HUD) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Telecine Scanlines", style = MaterialTheme.typography.bodyMedium)
                            Switch(checked = archiveScanlines, onCheckedChange = { archiveScanlines = it })
                        }
                    }

                    if (templateId == NewsTemplateId.EDITORIAL_QUOTE_CARD ||
                        templateId == NewsTemplateId.ARTICLE_PUSH_IN_25D ||
                        templateId == NewsTemplateId.CALLOUT_ANNOTATOR
                    ) {
                        NewsSliderRow(
                            label = "Deckle / Hand Roughness",
                            valueText = "${(styleConfig.roughEdgeIntensity * 100f).roundToInt()}%",
                            value = styleConfig.roughEdgeIntensity,
                            range = 0f..1f,
                            onValueChange = { styleConfig = styleConfig.copy(roughEdgeIntensity = it) },
                        )
                    }

                    // Derive the slider cap from the model's MAX_DURATION_MS (60s) instead of a hard
                    // 20s floor: new graphics were unreachable beyond 20s while the model allows 60s.
                    val maxDurationBound = remember(editingBase?.id) {
                        maxOf(NewsOverlayItem.MAX_DURATION_MS.toFloat(), durationMs.toFloat())
                    }
                    val durationRange = if (templateId == NewsTemplateId.STINGER_WIPE) {
                        NewsOverlayItem.STINGER_MIN_DURATION_MS.toFloat()..NewsOverlayItem.STINGER_MAX_DURATION_MS.toFloat()
                    } else {
                        NewsOverlayItem.MIN_DURATION_MS.toFloat()..maxDurationBound
                    }
                    NewsSliderRow(
                        label = "Duration",
                        valueText = String.format(Locale.US, "%.1fs", durationMs / 1_000.0),
                        value = durationMs.toFloat(),
                        range = durationRange,
                        onValueChange = { durationMs = it.toLong() },
                    )
                    NewsSliderRow(
                        label = "Text Size",
                        valueText = "${(styleConfig.fontScale * 100f).roundToInt()}%",
                        value = styleConfig.fontScale,
                        range = 0.75f..1.5f,
                        onValueChange = { styleConfig = styleConfig.copy(fontScale = it) },
                    )
                    if (templateId != NewsTemplateId.STINGER_WIPE && templateId != NewsTemplateId.CALLOUT_ANNOTATOR) {
                        NewsSliderRow(
                            label = "Background Opacity",
                            valueText = "${(styleConfig.backgroundOpacity * 100f).roundToInt()}%",
                            value = styleConfig.backgroundOpacity,
                            range = 0.35f..1.0f,
                            onValueChange = { styleConfig = styleConfig.copy(backgroundOpacity = it) },
                        )
                    }
                }

                NewsStudioTab.LAYERS -> {
                    if (overlays.isEmpty()) {
                        Surface(
                            color = Color(0xFF151C2C),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "No news graphics on this timeline yet. Pick a template and tap Add at Playhead below.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFCBD5E1),
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (item in overlays) {
                                Surface(
                                    color = Color(0xFF111827),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSeekTo(item.startTimeMs) },
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 2.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Surface(
                                                color = Color(0xFF3F1D2B),
                                                shape = RoundedCornerShape(6.dp),
                                            ) {
                                                Text(
                                                    text = String.format(Locale.US, "%.1fs", item.startTimeMs / 1_000.0),
                                                    style = MediaProTimecodeStyle,
                                                    color = Color(0xFFFCA5A5),
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                                )
                                            }
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = item.headline.ifBlank { formatNewsTemplateName(item.templateId) },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = Color.White,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = formatNewsTemplateName(item.templateId),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = Color(0xFF94A3B8),
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End,
                                        ) {
                                            IconButton(
                                                onClick = { loadForEdit(item) },
                                                modifier = Modifier.size(48.dp),
                                            ) {
                                                Icon(Icons.Rounded.Edit, contentDescription = "Edit news overlay", modifier = Modifier.size(18.dp))
                                            }
                                            IconButton(
                                                onClick = {
                                                    val copy = item.copy(
                                                        id = UUID.randomUUID().toString(),
                                                        startTimeMs = item.endTimeMs,
                                                    )
                                                    onAddOverlay(copy)
                                                },
                                                modifier = Modifier.size(48.dp),
                                            ) {
                                                Icon(Icons.Rounded.ContentCopy, contentDescription = "Duplicate news overlay", modifier = Modifier.size(18.dp))
                                            }
                                            IconButton(
                                                onClick = {
                                                    if (editingBase?.id == item.id) {
                                                        editingBase = null
                                                        draftId = UUID.randomUUID().toString()
                                                    }
                                                    onRemoveOverlay(item.id)
                                                },
                                                modifier = Modifier.size(48.dp),
                                            ) {
                                                Icon(
                                                    Icons.Rounded.Delete,
                                                    contentDescription = "Delete news overlay",
                                                    tint = MaterialTheme.colorScheme.error,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Pinned Primary CTA Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (editingBase != null) {
                OutlinedButton(
                    onClick = {
                        editingBase = null
                        draftId = UUID.randomUUID().toString()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("New Graphic")
                }
            }
            Button(
                onClick = {
                    val livePlayheadMs = playheadFlow.value.coerceAtLeast(0L)
                    if (editingBase != null) {
                        onUpdateOverlay(buildDraftItem(snapshotClock = true))
                    } else {
                        onAddOverlay(buildDraftItem(overrideStartMs = livePlayheadMs, snapshotClock = true))
                    }
                    editingBase = null
                    draftId = UUID.randomUUID().toString()
                    activeTab = NewsStudioTab.LAYERS
                },
                modifier = Modifier.weight(1.4f),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (editingBase != null) "Save Changes" else "Add at Playhead")
            }
        }
    }
}

/**
 * Leaf-isolated 15 Hz live broadcast preview stage so ticker/tally/sweep animation
 * never recomposes the parent sheet's text fields, sliders, or template cards.
 */
@Composable
private fun NewsLivePreviewStage(
    draftItem: NewsOverlayItem,
    previewPortrait: Boolean,
    onTogglePortrait: () -> Unit,
) {
    val previewRenderer = remember { NewsCanvasRenderer() }
    var previewTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(draftItem.templateId) {
        previewTick = 0
        while (true) {
            delay(66L)
            previewTick = (previewTick + 1) % 600
        }
    }
    val previewDurationMs = draftItem.durationMs.coerceIn(600L, 4_500L)
    val previewAnim = remember(previewTick, draftItem.templateId, draftItem.motion, previewDurationMs) {
        val initialOffsetMs = minOf(450L, previewDurationMs / 3L)
        val loopMs = (previewTick * 66L + initialOffsetMs) % previewDurationMs
        NewsOverlayLayout.evaluateAnimation(
            item = draftItem.copy(startTimeMs = 0L, durationMs = previewDurationMs),
            timeMs = loopMs,
        )
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (previewPortrait) 168.dp else 132.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0B111E), Color(0xFF172235), Color(0xFF070B12)),
                ),
            )
            .border(1.dp, Color(0xFF334155), RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = if (previewPortrait) {
                Modifier
                    .fillMaxHeight()
                    .aspectRatio(9f / 16f)
            } else {
                Modifier
                    .fillMaxHeight()
                    .aspectRatio(16f / 9f)
            },
        ) {
            Canvas(modifier = Modifier.fillMaxSize().clipToBounds()) {
                previewRenderer.drawSingle(
                    canvas = drawContext.canvas.nativeCanvas,
                    item = draftItem,
                    anim = previewAnim,
                    widthPx = size.width.toInt(),
                    heightPx = size.height.toInt(),
                )
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clickable(
                    onClickLabel = "Toggle preview aspect ratio",
                    role = androidx.compose.ui.semantics.Role.Button,
                    onClick = onTogglePortrait,
                )
                .padding(6.dp),
            contentAlignment = Alignment.TopEnd,
        ) {
            Surface(
                color = Color(0xCC0B0F17),
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = if (previewPortrait) "9:16" else "16:9",
                    style = MediaProTimecodeStyle,
                    color = Color(0xFF38BDF8),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun NewsTemplateCard(
    templateId: NewsTemplateId,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accentColor = when (NewsOverlayItem.defaultThemeFor(templateId)) {
        NewsThemeVariant.BROADCAST_RED -> Color(0xFFEF4444)
        NewsThemeVariant.CREAM_PAPER -> Color(0xFFF59E0B)
        NewsThemeVariant.DARK_NOIR -> Color(0xFF22D3EE)
        NewsThemeVariant.SLATE_BLUE -> Color(0xFF38BDF8)
    }
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 56.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0xFF1E293B) else Color(0xFF111827))
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) accentColor else Color(0xFF334155),
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .width(4.dp)
                    .height(14.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accentColor),
            )
            Text(
                text = formatNewsTemplateName(templateId),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                maxLines = 2,
            )
        }
        Text(
            text = templateSubtitle(templateId),
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFF94A3B8),
            maxLines = 2,
        )
    }
}

@Composable
private fun NewsSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(valueText, style = MediaProTimecodeStyle, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
        )
    }
}

private fun matchesCategory(id: NewsTemplateId, cat: NewsCategoryFilter): Boolean = when (cat) {
    NewsCategoryFilter.ALL -> true
    NewsCategoryFilter.BREAKING -> id in setOf(
        NewsTemplateId.BREAKING_DESK_16_9,
        NewsTemplateId.BREAKING_SHORTS_9_16,
        NewsTemplateId.SPEAKER_LOWER_THIRD,
        NewsTemplateId.L_BAR_STUDIO_FRAME,
    )
    NewsCategoryFilter.EDITORIAL -> id in setOf(
        NewsTemplateId.EDITORIAL_QUOTE_CARD,
        NewsTemplateId.ARTICLE_PUSH_IN_25D,
        NewsTemplateId.OTS_TOPIC_CARD,
        NewsTemplateId.DUAL_BOX_SPLIT,
    )
    NewsCategoryFilter.DATA_LIVE -> id in setOf(
        NewsTemplateId.STAT_PROOF_CARD,
        NewsTemplateId.DATA_TICKER_DESK,
        NewsTemplateId.LIVE_BUG_CLOCK,
        NewsTemplateId.TIMELINE_SCRUBBER,
    )
    NewsCategoryFilter.HUD_FX -> id in setOf(
        NewsTemplateId.STINGER_WIPE,
        NewsTemplateId.CALLOUT_ANNOTATOR,
        NewsTemplateId.SOURCE_ARCHIVE_HUD,
    )
}

private fun formatNewsTemplateName(id: NewsTemplateId): String = when (id) {
    NewsTemplateId.BREAKING_DESK_16_9 -> "Split-Flap Wire Desk"
    NewsTemplateId.BREAKING_SHORTS_9_16 -> "Torn-Tape Flash"
    NewsTemplateId.EDITORIAL_QUOTE_CARD -> "Broadsheet Cutout"
    NewsTemplateId.SPEAKER_LOWER_THIRD -> "Keyline Nameplate"
    NewsTemplateId.STAT_PROOF_CARD -> "Telemetry Readout"
    NewsTemplateId.DATA_TICKER_DESK -> "LED Exchange Ribbon"
    NewsTemplateId.LIVE_BUG_CLOCK -> "Tally Lamp + SMPTE"
    NewsTemplateId.OTS_TOPIC_CARD -> "Studio Monitor OTS"
    NewsTemplateId.STINGER_WIPE -> "Shutter-Blade Wipe"
    NewsTemplateId.CALLOUT_ANNOTATOR -> "Forensic Marker"
    NewsTemplateId.SOURCE_ARCHIVE_HUD -> "Microfilm Slate"
    NewsTemplateId.DUAL_BOX_SPLIT -> "Satellite Dual-Feed"
    NewsTemplateId.ARTICLE_PUSH_IN_25D -> "2.5D Press Clipping"
    NewsTemplateId.TIMELINE_SCRUBBER -> "Vernier Chronology"
    NewsTemplateId.L_BAR_STUDIO_FRAME -> "Control-Room L-Bar"
}

private fun templateSubtitle(id: NewsTemplateId): String = when (id) {
    NewsTemplateId.BREAKING_DESK_16_9 -> "Chamfered rail + wire crawl"
    NewsTemplateId.BREAKING_SHORTS_9_16 -> "Hazard tape + ink strips"
    NewsTemplateId.EDITORIAL_QUOTE_CARD -> "Deckle paper + marker sweep"
    NewsTemplateId.SPEAKER_LOWER_THIRD -> "Stepped Swiss index spine"
    NewsTemplateId.STAT_PROOF_CARD -> "Brackets + 18-bar LED meter"
    NewsTemplateId.DATA_TICKER_DESK -> "Dot-matrix + UP/DOWN chips"
    NewsTemplateId.LIVE_BUG_CLOCK -> "Camera tally + HH:MM:SS"
    NewsTemplateId.OTS_TOPIC_CARD -> "3D bezel + multi-line brief"
    NewsTemplateId.STINGER_WIPE -> "3-blade kinetic aperture"
    NewsTemplateId.CALLOUT_ANNOTATOR -> "Grease-pencil + FOIA redact"
    NewsTemplateId.SOURCE_ARCHIVE_HUD -> "Viewfinder + year stamp"
    NewsTemplateId.DUAL_BOX_SPLIT -> "Twin apertures + signal link"
    NewsTemplateId.ARTICLE_PUSH_IN_25D -> "Tilted newspaper push-in"
    NewsTemplateId.TIMELINE_SCRUBBER -> "Calibrated ticks + vernier"
    NewsTemplateId.L_BAR_STUDIO_FRAME -> "Telemetry column + headline rail"
}

private fun defaultHeadlineFor(id: NewsTemplateId): String = when (id) {
    NewsTemplateId.STAT_PROOF_CARD -> "94.2%"
    NewsTemplateId.SPEAKER_LOWER_THIRD -> "ALEX RIVERA"
    NewsTemplateId.STINGER_WIPE -> "BREAKING"
    NewsTemplateId.EDITORIAL_QUOTE_CARD -> "The evidence pointed to a system nobody was watching."
    NewsTemplateId.ARTICLE_PUSH_IN_25D -> "Internal memos reveal coordinated shift across three regional hubs."
    NewsTemplateId.SOURCE_ARCHIVE_HUD -> "PUBLIC ARCHIVE REEL 04"
    NewsTemplateId.TIMELINE_SCRUBBER -> "Emergency Directive Signed"
    NewsTemplateId.CALLOUT_ANNOTATOR -> "EXHIBIT A"
    NewsTemplateId.DUAL_BOX_SPLIT -> "SATELLITE LINK ACTIVE"
    else -> "BREAKING: LIVE WIRE DISPATCH"
}

private fun defaultSublineFor(id: NewsTemplateId): String = when (id) {
    NewsTemplateId.STAT_PROOF_CARD -> "Verified signal accuracy across 14 districts"
    NewsTemplateId.SPEAKER_LOWER_THIRD -> "Senior Investigative Correspondent"
    NewsTemplateId.EDITORIAL_QUOTE_CARD -> "Special Investigative Desk"
    NewsTemplateId.ARTICLE_PUSH_IN_25D -> "THE DAILY DISPATCH"
    NewsTemplateId.STINGER_WIPE -> "SPECIAL REPORT"
    else -> "On-the-ground coverage from Studio Desk"
}

private fun defaultBadgeFor(id: NewsTemplateId): String = when (id) {
    NewsTemplateId.DATA_TICKER_DESK -> "MARKETS"
    NewsTemplateId.LIVE_BUG_CLOCK -> "ON AIR"
    NewsTemplateId.OTS_TOPIC_CARD -> "TOPIC BRIEF"
    NewsTemplateId.L_BAR_STUDIO_FRAME -> "STUDIO 01"
    NewsTemplateId.CALLOUT_ANNOTATOR -> "REDACTED"
    NewsTemplateId.EDITORIAL_QUOTE_CARD -> "SPECIAL DISPATCH"
    NewsTemplateId.STAT_PROOF_CARD -> "TELEMETRY"
    else -> "BREAKING"
}
