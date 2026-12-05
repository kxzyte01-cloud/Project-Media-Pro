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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.projectmediapro.core.designsystem.theme.MediaProTimecodeStyle
import com.projectmediapro.core.model.NewsAnimState
import com.projectmediapro.core.model.NewsBrandPreset
import com.projectmediapro.core.model.NewsCalloutMode
import com.projectmediapro.core.model.NewsClockMode
import com.projectmediapro.core.model.NewsContentConfig
import com.projectmediapro.core.model.NewsCorner
import com.projectmediapro.core.model.NewsMotionConfig
import com.projectmediapro.core.model.NewsMotionStyle
import com.projectmediapro.core.model.NewsOverlayItem
import com.projectmediapro.core.model.NewsStyleConfig
import com.projectmediapro.core.model.NewsTemplateId
import com.projectmediapro.core.model.NewsThemeVariant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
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
 *   never recompose on animation frames).
 * - 3 clean studio tabs: Templates (15 categorized cards), Edit & Style (brand presets, motion,
 *   clock/callout controls, timing), and Active Layers (tap-to-seek, edit, duplicate, delete).
 * - Preserves all unexposed [NewsContentConfig] / [NewsMotionConfig] fields on edit.
 */
@Composable
fun NewsStudioSheet(
    overlays: List<NewsOverlayItem>,
    playheadFlow: StateFlow<Long>,
    onAddOverlay: (NewsOverlayItem) -> Unit,
    onUpdateOverlay: (NewsOverlayItem) -> Unit,
    onRemoveOverlay: (String) -> Unit,
    onApplyBrandToAll: (NewsBrandPreset) -> Unit,
    onSeekTo: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var activeTab by remember { mutableStateOf(NewsStudioTab.TEMPLATES) }
    var category by remember { mutableStateOf(NewsCategoryFilter.ALL) }
    var editingBase by remember { mutableStateOf<NewsOverlayItem?>(null) }

    var templateId by remember { mutableStateOf(NewsTemplateId.BREAKING_DESK_16_9) }
    var headline by remember { mutableStateOf("BREAKING: LIVE STUDIO UPDATE") }
    var subline by remember { mutableStateOf("On-the-ground coverage from Studio Desk") }
    var badgeLabel by remember { mutableStateOf("BREAKING") }
    var tickerText by remember { mutableStateOf("LIVE COVERAGE  •  VERIFIED REPORT  •  STAY TUNED") }
    var locationLabel by remember { mutableStateOf("STUDIO DESK") }
    var yearTag by remember { mutableStateOf("2026") }
    var theme by remember { mutableStateOf(NewsOverlayItem.defaultThemeFor(NewsTemplateId.BREAKING_DESK_16_9)) }
    var styleConfig by remember { mutableStateOf(NewsStyleConfig()) }
    var motionStyle by remember { mutableStateOf(NewsMotionStyle.SLIDE) }
    var corner by remember { mutableStateOf(NewsCorner.TOP_LEFT) }
    var calloutMode by remember { mutableStateOf(NewsCalloutMode.CIRCLE) }
    var clockMode by remember { mutableStateOf(NewsClockMode.SYSTEM_TIME) }
    var showLiveDot by remember { mutableStateOf(true) }
    var startMs by remember { mutableLongStateOf(playheadFlow.value.coerceAtLeast(0L)) }
    var durationMs by remember { mutableLongStateOf(NewsOverlayItem.defaultDurationMsFor(NewsTemplateId.BREAKING_DESK_16_9)) }
    var previewPortrait by remember { mutableStateOf(false) }

    fun buildDraftItem(overrideStartMs: Long? = null): NewsOverlayItem {
        val base = editingBase
        val baseContent = base?.content ?: NewsContentConfig()
        val baseMotion = base?.motion ?: NewsMotionConfig()
        return NewsOverlayItem(
            id = base?.id ?: UUID.randomUUID().toString(),
            templateId = templateId,
            headline = headline.ifBlank { defaultHeadlineFor(templateId) },
            subline = subline,
            badgeLabel = badgeLabel,
            tickerText = tickerText,
            theme = theme,
            startTimeMs = (overrideStartMs ?: startMs).coerceAtLeast(0L),
            durationMs = durationMs.coerceIn(NewsOverlayItem.MIN_DURATION_MS, NewsOverlayItem.MAX_DURATION_MS),
            content = baseContent.copy(
                locationLabel = locationLabel,
                yearTag = yearTag,
                calloutMode = calloutMode,
                clockMode = clockMode,
                showLiveDot = showLiveDot,
            ),
            style = styleConfig,
            motion = baseMotion.copy(
                inOutStyle = motionStyle,
                corner = corner,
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
        theme = item.theme
        styleConfig = item.style
        motionStyle = item.motion.inOutStyle
        corner = item.motion.corner
        calloutMode = item.content.calloutMode
        clockMode = item.content.clockMode
        showLiveDot = item.content.showLiveDot
        startMs = item.startTimeMs
        durationMs = item.durationMs
        activeTab = NewsStudioTab.EDIT
    }

    fun selectTemplate(next: NewsTemplateId) {
        templateId = next
        theme = NewsOverlayItem.defaultThemeFor(next)
        styleConfig = styleConfig.copy(useCustomColors = false)
        durationMs = NewsOverlayItem.defaultDurationMsFor(next)
        if (editingBase == null) {
            headline = defaultHeadlineFor(next)
            subline = defaultSublineFor(next)
            badgeLabel = defaultBadgeFor(next)
        }
    }

    val draftItem = buildDraftItem()

    Column(
        modifier = Modifier
            .fillMaxWidth()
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

        // 3. Pinned 3-Tab Switcher
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (tab in NewsStudioTab.entries) {
                val label = if (tab == NewsStudioTab.LAYERS && overlays.isNotEmpty()) {
                    "${tab.label} (${overlays.size})"
                } else {
                    tab.label
                }
                FilterChip(
                    selected = activeTab == tab,
                    onClick = { activeTab = tab },
                    label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.weight(1f),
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
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                                    val matching = NewsBrandPreset.BUILT_IN_PRESETS.firstOrNull { it.themeVariant == theme }
                                        ?: NewsBrandPreset.BUILT_IN_PRESETS.first()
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
                                selected = theme == preset.themeVariant,
                                onClick = {
                                    theme = preset.themeVariant
                                    styleConfig = styleConfig.copy(
                                        primaryColorArgb = preset.primaryColorArgb,
                                        secondaryColorArgb = preset.secondaryColorArgb,
                                        textColorArgb = preset.textColorArgb,
                                        highlightColorArgb = preset.highlightColorArgb,
                                        cornerRadiusDp = preset.cornerRadiusDp,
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
                    if (templateId == NewsTemplateId.SOURCE_ARCHIVE_HUD || templateId == NewsTemplateId.TIMELINE_SCRUBBER) {
                        OutlinedTextField(
                            value = yearTag,
                            onValueChange = { yearTag = it },
                            label = { Text("Year / Date Tag") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                    }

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
                    }
                    if (templateId == NewsTemplateId.LIVE_BUG_CLOCK) {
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Pulsing LIVE Dot", style = MaterialTheme.typography.bodyMedium)
                            Switch(checked = showLiveDot, onCheckedChange = { showLiveDot = it })
                        }
                    }

                    NewsSliderRow(
                        label = "Duration",
                        valueText = String.format(Locale.US, "%.1fs", durationMs / 1_000.0),
                        value = durationMs.toFloat(),
                        range = 1_000f..20_000f,
                        onValueChange = { durationMs = it.toLong() },
                    )
                    NewsSliderRow(
                        label = "Text Size",
                        valueText = "${(styleConfig.fontScale * 100f).roundToInt()}%",
                        value = styleConfig.fontScale,
                        range = 0.75f..1.5f,
                        onValueChange = { styleConfig = styleConfig.copy(fontScale = it) },
                    )
                    NewsSliderRow(
                        label = "Background Opacity",
                        valueText = "${(styleConfig.backgroundOpacity * 100f).roundToInt()}%",
                        value = styleConfig.backgroundOpacity,
                        range = 0.35f..1.0f,
                        onValueChange = { styleConfig = styleConfig.copy(backgroundOpacity = it) },
                    )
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
                                                    if (editingBase?.id == item.id) editingBase = null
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
                    onClick = { editingBase = null },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("New Graphic")
                }
            }
            Button(
                onClick = {
                    val livePlayheadMs = playheadFlow.value.coerceAtLeast(0L)
                    if (editingBase != null) {
                        onUpdateOverlay(buildDraftItem())
                    } else {
                        onAddOverlay(buildDraftItem(overrideStartMs = livePlayheadMs))
                    }
                    editingBase = null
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
 * Leaf-isolated 15 Hz live broadcast preview stage so ticker/LIVE dot animation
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
    LaunchedEffect(Unit) {
        while (true) {
            delay(66L)
            previewTick = (previewTick + 1) % 600
        }
    }
    val previewAnim = remember(previewTick) {
        val elapsed = 0.8f + (previewTick * 0.066f)
        val norm = ((previewTick % 90) / 90f).coerceIn(0f, 1f)
        NewsAnimState(
            visible = true,
            alpha = 1f,
            slideProgress = 1f,
            highlightProgress = 1f,
            elapsedSec = elapsed,
            normalizedProgress = norm,
            isStaticHold = false,
        )
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (previewPortrait) 168.dp else 128.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0F172A), Color(0xFF1E293B), Color(0xFF090D16)),
                ),
            )
            .border(1.dp, Color(0xFF334155), RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(if (previewPortrait) 0.42f else 1f)
                .fillMaxSize(),
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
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
                .clickable(onClick = onTogglePortrait)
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
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(14.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accentColor),
            )
            Text(
                text = formatNewsTemplateName(templateId),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = templateSubtitle(templateId),
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFF94A3B8),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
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
    NewsTemplateId.BREAKING_DESK_16_9 -> "Breaking Desk"
    NewsTemplateId.BREAKING_SHORTS_9_16 -> "Shorts Breaking"
    NewsTemplateId.EDITORIAL_QUOTE_CARD -> "Editorial Quote"
    NewsTemplateId.SPEAKER_LOWER_THIRD -> "Speaker Lower 3rd"
    NewsTemplateId.STAT_PROOF_CARD -> "Stat Proof Card"
    NewsTemplateId.DATA_TICKER_DESK -> "Live Data Ticker"
    NewsTemplateId.LIVE_BUG_CLOCK -> "LIVE Bug + Clock"
    NewsTemplateId.OTS_TOPIC_CARD -> "OTS Topic Card"
    NewsTemplateId.STINGER_WIPE -> "Stinger Wipe"
    NewsTemplateId.CALLOUT_ANNOTATOR -> "Callout Marker"
    NewsTemplateId.SOURCE_ARCHIVE_HUD -> "Archive HUD"
    NewsTemplateId.DUAL_BOX_SPLIT -> "Dual Box Split"
    NewsTemplateId.ARTICLE_PUSH_IN_25D -> "2.5D Article Card"
    NewsTemplateId.TIMELINE_SCRUBBER -> "Timeline Scrubber"
    NewsTemplateId.L_BAR_STUDIO_FRAME -> "L-Bar Studio"
}

private fun templateSubtitle(id: NewsTemplateId): String = when (id) {
    NewsTemplateId.BREAKING_DESK_16_9 -> "Lower-third + ticker"
    NewsTemplateId.BREAKING_SHORTS_9_16 -> "Vertical top impact"
    NewsTemplateId.EDITORIAL_QUOTE_CARD -> "Paper + highlight sweep"
    NewsTemplateId.SPEAKER_LOWER_THIRD -> "Anchor / guest nameplate"
    NewsTemplateId.STAT_PROOF_CARD -> "Bold animated metric"
    NewsTemplateId.DATA_TICKER_DESK -> "Scrolling market strip"
    NewsTemplateId.LIVE_BUG_CLOCK -> "Corner badge + clock"
    NewsTemplateId.OTS_TOPIC_CARD -> "Over-shoulder box"
    NewsTemplateId.STINGER_WIPE -> "Full-screen transition"
    NewsTemplateId.CALLOUT_ANNOTATOR -> "Circle / underline / redact"
    NewsTemplateId.SOURCE_ARCHIVE_HUD -> "Year + citation HUD"
    NewsTemplateId.DUAL_BOX_SPLIT -> "2-feed split frame"
    NewsTemplateId.ARTICLE_PUSH_IN_25D -> "Zooming press cutout"
    NewsTemplateId.TIMELINE_SCRUBBER -> "Chronology progress bar"
    NewsTemplateId.L_BAR_STUDIO_FRAME -> "Side panel + banner"
}

private fun defaultHeadlineFor(id: NewsTemplateId): String = when (id) {
    NewsTemplateId.STAT_PROOF_CARD -> "94.2%"
    NewsTemplateId.SPEAKER_LOWER_THIRD -> "Alex Rivera"
    NewsTemplateId.STINGER_WIPE -> "BREAKING"
    NewsTemplateId.EDITORIAL_QUOTE_CARD, NewsTemplateId.ARTICLE_PUSH_IN_25D -> "A turning point in modern journalism."
    NewsTemplateId.SOURCE_ARCHIVE_HUD -> "PUBLIC ARCHIVE REEL"
    NewsTemplateId.TIMELINE_SCRUBBER -> "Key Milestone Reached"
    else -> "BREAKING: LIVE STUDIO UPDATE"
}

private fun defaultSublineFor(id: NewsTemplateId): String = when (id) {
    NewsTemplateId.STAT_PROOF_CARD -> "Verified audience growth"
    NewsTemplateId.SPEAKER_LOWER_THIRD -> "Senior Correspondent"
    NewsTemplateId.EDITORIAL_QUOTE_CARD, NewsTemplateId.ARTICLE_PUSH_IN_25D -> "Special Report Desk"
    else -> "On-the-ground coverage from Studio Desk"
}

private fun defaultBadgeFor(id: NewsTemplateId): String = when (id) {
    NewsTemplateId.DATA_TICKER_DESK -> "MARKETS"
    NewsTemplateId.LIVE_BUG_CLOCK -> "LIVE"
    NewsTemplateId.OTS_TOPIC_CARD -> "TOPIC"
    NewsTemplateId.L_BAR_STUDIO_FRAME -> "STUDIO"
    else -> "BREAKING"
}
