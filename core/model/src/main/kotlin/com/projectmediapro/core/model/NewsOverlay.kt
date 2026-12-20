package com.projectmediapro.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class NewsTemplateId {
    BREAKING_DESK_16_9,
    BREAKING_SHORTS_9_16,
    EDITORIAL_QUOTE_CARD,
    SPEAKER_LOWER_THIRD,
    STAT_PROOF_CARD,
    DATA_TICKER_DESK,
    LIVE_BUG_CLOCK,
    OTS_TOPIC_CARD,
    STINGER_WIPE,
    CALLOUT_ANNOTATOR,
    SOURCE_ARCHIVE_HUD,
    DUAL_BOX_SPLIT,
    ARTICLE_PUSH_IN_25D,
    TIMELINE_SCRUBBER,
    L_BAR_STUDIO_FRAME,
}

@Serializable
enum class NewsThemeVariant {
    BROADCAST_RED,
    CREAM_PAPER,
    DARK_NOIR,
    SLATE_BLUE,
}

@Serializable
enum class NewsCorner {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
}

@Serializable
enum class NewsMotionStyle {
    SLIDE,
    WIPE,
    POP,
    FADE,
    NONE,
}

@Serializable
enum class NewsCalloutMode {
    CIRCLE,
    UNDERLINE,
    REDACTION_BAR,
}

@Serializable
enum class NewsClockMode {
    OFF,
    SYSTEM_TIME,
    CUSTOM_START,
}

@Serializable
enum class TrendDirection {
    UP,
    DOWN,
    NEUTRAL,
}

@Serializable
data class TickerItem(
    val text: String,
    val delta: String = "",
    val trend: TrendDirection = TrendDirection.NEUTRAL,
)

@Serializable
data class NewsContentConfig(
    val tab1Label: String = "BREAKING",
    val tab2Label: String = "LIVE",
    val locationLabel: String = "STUDIO DESK",
    val clockMode: NewsClockMode = NewsClockMode.SYSTEM_TIME,
    val customClockStartMinutes: Int = 9 * 60 + 30,
    val systemClockStartMinutes: Int = -1,
    val imageUri: String = "",
    val logoUri: String = "",
    val tickerItems: List<TickerItem> = emptyList(),
    val tickerSeparator: String = "•",
    val tickerChipMode: Boolean = false,
    val yearTag: String = "2026",
    val calloutMode: NewsCalloutMode = NewsCalloutMode.CIRCLE,
    val showChevrons: Boolean = true,
    val showLiveDot: Boolean = true,
    val archiveScanlines: Boolean = false,
    val wipeRightToLeft: Boolean = false,
    val dualBoxLeftLabel: String = "ANCHOR",
    val dualBoxRightLabel: String = "LIVE FEED",
    val sidebarHeadline: String = "",
)

@Serializable
data class NewsStyleConfig(
    val primaryColorArgb: Long = 0xFFD91E2AL,
    val secondaryColorArgb: Long = 0xFF121620L,
    val textColorArgb: Long = 0xFFFFFFFFL,
    val highlightColorArgb: Long = 0xFFFACC15L,
    val fontScale: Float = 1f,
    val backgroundOpacity: Float = 0.94f,
    val cornerRadiusDp: Float = 8f,
    val roughEdgeIntensity: Float = 0.45f,
    val strokeWidthDp: Float = 6f,
    val useCustomColors: Boolean = false,
)

@Serializable
data class NewsMotionConfig(
    val inOutStyle: NewsMotionStyle = NewsMotionStyle.SLIDE,
    val animationSpeed: Float = 1f,
    val tickerSpeedPxPerSec: Float = 120f,
    val lineStaggerMs: Long = 220L,
    val corner: NewsCorner = NewsCorner.TOP_LEFT,
    val anchorX: Float = 0.5f,
    val anchorY: Float = 0.5f,
    val scale: Float = 1f,
    val rotationDegrees: Float = 0f,
    val safeZoneLock: Boolean = true,
)

@Serializable
data class NewsBrandPreset(
    val id: String,
    val name: String,
    val logoUri: String = "",
    val primaryColorArgb: Long,
    val secondaryColorArgb: Long,
    val textColorArgb: Long,
    val highlightColorArgb: Long = 0xFFFACC15L,
    val fontScale: Float = 1f,
    val cornerRadiusDp: Float = 8f,
    val themeVariant: NewsThemeVariant = NewsThemeVariant.BROADCAST_RED,
    val builtIn: Boolean = false,
) {
    companion object {
        val BUILT_IN_PRESETS: List<NewsBrandPreset> = listOf(
            NewsBrandPreset("builtin_broadcast_crimson", "Broadcast Crimson", primaryColorArgb = 0xFFD91E2AL, secondaryColorArgb = 0xFF121620L, textColorArgb = 0xFFFFFFFFL, highlightColorArgb = 0xFFFACC15L, cornerRadiusDp = 6f, themeVariant = NewsThemeVariant.BROADCAST_RED, builtIn = true),
            NewsBrandPreset("builtin_global_cobalt", "Global Cobalt", primaryColorArgb = 0xFF1D4ED8L, secondaryColorArgb = 0xFF0F172AL, textColorArgb = 0xFFF8FAFCL, highlightColorArgb = 0xFF38BDF8L, cornerRadiusDp = 8f, themeVariant = NewsThemeVariant.SLATE_BLUE, builtIn = true),
            NewsBrandPreset("builtin_editorial_cream", "Editorial Cream", primaryColorArgb = 0xFFC81E2BL, secondaryColorArgb = 0xFFF5EFE0L, textColorArgb = 0xFF151821L, highlightColorArgb = 0xFFFFE548L, cornerRadiusDp = 10f, themeVariant = NewsThemeVariant.CREAM_PAPER, builtIn = true),
            NewsBrandPreset("builtin_dark_noir", "Dark Noir", primaryColorArgb = 0xFFF59E0BL, secondaryColorArgb = 0xFF0D1119L, textColorArgb = 0xFFF9FAFBL, highlightColorArgb = 0xFF22D3EEL, cornerRadiusDp = 8f, themeVariant = NewsThemeVariant.DARK_NOIR, builtIn = true),
        )
    }
}

@Serializable
data class NewsOverlayItem(
    val id: String,
    val templateId: NewsTemplateId,
    val headline: String,
    val subline: String = "",
    val badgeLabel: String = "",
    val tickerText: String = "",
    val theme: NewsThemeVariant = defaultThemeFor(templateId),
    val startTimeMs: Long = 0L,
    val durationMs: Long = defaultDurationMsFor(templateId),
    val content: NewsContentConfig = NewsContentConfig(),
    val style: NewsStyleConfig = NewsStyleConfig(),
    val motion: NewsMotionConfig = NewsMotionConfig(),
) {
    val endTimeMs: Long
        get() = TimelineSanitizer.saturatingAdd(startTimeMs.coerceAtLeast(0L), durationMs.coerceAtLeast(MIN_DURATION_MS))

    fun withBrandPreset(preset: NewsBrandPreset): NewsOverlayItem = copy(
        theme = preset.themeVariant,
        content = if (preset.logoUri.isNotBlank()) content.copy(logoUri = preset.logoUri) else content,
        style = style.copy(
            primaryColorArgb = preset.primaryColorArgb,
            secondaryColorArgb = preset.secondaryColorArgb,
            textColorArgb = preset.textColorArgb,
            highlightColorArgb = preset.highlightColorArgb,
            fontScale = preset.fontScale,
            cornerRadiusDp = preset.cornerRadiusDp,
            useCustomColors = true,
        ),
    )

    companion object {
        const val MIN_DURATION_MS: Long = 600L
        const val MAX_DURATION_MS: Long = 60_000L
        const val STINGER_MIN_DURATION_MS: Long = 600L
        const val STINGER_MAX_DURATION_MS: Long = 1_500L

        fun defaultThemeFor(templateId: NewsTemplateId): NewsThemeVariant = when (templateId) {
            NewsTemplateId.EDITORIAL_QUOTE_CARD, NewsTemplateId.ARTICLE_PUSH_IN_25D -> NewsThemeVariant.CREAM_PAPER
            NewsTemplateId.SPEAKER_LOWER_THIRD, NewsTemplateId.OTS_TOPIC_CARD, NewsTemplateId.DUAL_BOX_SPLIT -> NewsThemeVariant.SLATE_BLUE
            NewsTemplateId.STAT_PROOF_CARD, NewsTemplateId.DATA_TICKER_DESK, NewsTemplateId.SOURCE_ARCHIVE_HUD, NewsTemplateId.TIMELINE_SCRUBBER -> NewsThemeVariant.DARK_NOIR
            else -> NewsThemeVariant.BROADCAST_RED
        }

        fun defaultDurationMsFor(templateId: NewsTemplateId): Long = when (templateId) {
            NewsTemplateId.STINGER_WIPE -> 1_000L
            NewsTemplateId.STAT_PROOF_CARD -> 3_000L
            NewsTemplateId.CALLOUT_ANNOTATOR -> 3_500L
            NewsTemplateId.BREAKING_DESK_16_9 -> 6_000L
            NewsTemplateId.DATA_TICKER_DESK -> 7_000L
            NewsTemplateId.LIVE_BUG_CLOCK, NewsTemplateId.L_BAR_STUDIO_FRAME -> 10_000L
            else -> 5_000L
        }
    }
}

data class NewsAnimState(
    val visible: Boolean,
    val alpha: Float,
    val slideProgress: Float,
    val highlightProgress: Float,
    val elapsedSec: Float,
    val normalizedProgress: Float,
    val isStaticHold: Boolean,
)

/**
 * Cohesive one-tap broadcast packages (3-4 merged News presets) that stamp a coordinated,
 * z-ordered multi-element [NewsOverlayItem] stack at the playhead in a single undoable step.
 * Emits standard schema-v1 [NewsOverlayItem] records so existing projects and exports stay 100% compatible.
 */
enum class NewsPackagePreset(
    val title: String,
    val subtitle: String,
    val brandPresetId: String,
) {
    BREAKING_DESK(
        title = "Breaking Desk",
        subtitle = "Stinger + Breaking Bar + Live Clock",
        brandPresetId = "builtin_broadcast_crimson",
    ),
    PRIME_STUDIO(
        title = "Prime Studio",
        subtitle = "L-Bar Frame + Lower Third + Live Bug",
        brandPresetId = "builtin_global_cobalt",
    ),
    MARKETS_DATA(
        title = "Markets & Data",
        subtitle = "Data Ticker + Stat Card + Live Clock",
        brandPresetId = "builtin_dark_noir",
    ),
    INVESTIGATIVE(
        title = "Investigative",
        subtitle = "Archive HUD + Quote Card + Lower Third",
        brandPresetId = "builtin_editorial_cream",
    );

    fun resolveBrandPreset(): NewsBrandPreset =
        NewsBrandPreset.BUILT_IN_PRESETS.firstOrNull { it.id == brandPresetId }
            ?: NewsBrandPreset.BUILT_IN_PRESETS.first()

    /**
     * Builds the coordinated list of [NewsOverlayItem]s ordered back-to-front (matching
     * `NewsCanvasRenderer.drawAll` paint order).
     */
    fun buildOverlays(
        startTimeMs: Long,
        durationMs: Long = 6_000L,
        idProvider: () -> String,
    ): List<NewsOverlayItem> {
        val safeStart = startTimeMs.coerceAtLeast(0L)
        val safeDur = durationMs.coerceIn(NewsOverlayItem.MIN_DURATION_MS, NewsOverlayItem.MAX_DURATION_MS)
        val brand = resolveBrandPreset()

        val rawItems: List<NewsOverlayItem> = when (this) {
            BREAKING_DESK -> {
                val stingerDur = minOf(safeDur, 1_000L).coerceIn(
                    NewsOverlayItem.STINGER_MIN_DURATION_MS,
                    NewsOverlayItem.STINGER_MAX_DURATION_MS,
                )
                listOf(
                    NewsOverlayItem(
                        id = idProvider(),
                        templateId = NewsTemplateId.BREAKING_DESK_16_9,
                        headline = "BREAKING NEWS UPDATE",
                        subline = "Live developments from the studio desk",
                        badgeLabel = "BREAKING",
                        tickerText = "LIVE COVERAGE  •  DEVELOPING STORY  •  STAY TUNED FOR UPDATES",
                        startTimeMs = safeStart + 250L,
                        durationMs = (safeDur - 250L).coerceAtLeast(NewsOverlayItem.MIN_DURATION_MS),
                        content = NewsContentConfig(
                            tab1Label = "BREAKING",
                            tab2Label = "LIVE",
                            locationLabel = "STUDIO DESK",
                        ),
                    ),
                    NewsOverlayItem(
                        id = idProvider(),
                        templateId = NewsTemplateId.LIVE_BUG_CLOCK,
                        headline = "LIVE",
                        subline = "NEWSROOM",
                        badgeLabel = "LIVE",
                        startTimeMs = safeStart,
                        durationMs = safeDur,
                        content = NewsContentConfig(
                            locationLabel = "NEWSROOM",
                            clockMode = NewsClockMode.SYSTEM_TIME,
                            showLiveDot = true,
                        ),
                        motion = NewsMotionConfig(corner = NewsCorner.TOP_RIGHT),
                    ),
                    NewsOverlayItem(
                        id = idProvider(),
                        templateId = NewsTemplateId.STINGER_WIPE,
                        headline = "BREAKING NEWS",
                        badgeLabel = "LIVE",
                        startTimeMs = safeStart,
                        durationMs = stingerDur,
                        motion = NewsMotionConfig(inOutStyle = NewsMotionStyle.WIPE),
                    ),
                )
            }
            PRIME_STUDIO -> listOf(
                NewsOverlayItem(
                    id = idProvider(),
                    templateId = NewsTemplateId.L_BAR_STUDIO_FRAME,
                    headline = "PRIME EDITION",
                    subline = "Top stories & studio briefing",
                    badgeLabel = "TONIGHT",
                    tickerText = "GLOBAL BRIEFING  •  TECHNOLOGY  •  ECONOMY  •  SPECIAL REPORT",
                    startTimeMs = safeStart,
                    durationMs = safeDur,
                    content = NewsContentConfig(sidebarHeadline = "IN FOCUS"),
                ),
                NewsOverlayItem(
                    id = idProvider(),
                    templateId = NewsTemplateId.SPEAKER_LOWER_THIRD,
                    headline = "Anchor Name",
                    subline = "Senior Correspondent",
                    badgeLabel = "STUDIO",
                    startTimeMs = safeStart + 300L,
                    durationMs = (safeDur - 300L).coerceAtLeast(NewsOverlayItem.MIN_DURATION_MS),
                ),
                NewsOverlayItem(
                    id = idProvider(),
                    templateId = NewsTemplateId.LIVE_BUG_CLOCK,
                    headline = "LIVE",
                    subline = "PRIME DESK",
                    badgeLabel = "LIVE",
                    startTimeMs = safeStart,
                    durationMs = safeDur,
                    content = NewsContentConfig(locationLabel = "PRIME DESK", showLiveDot = true),
                    motion = NewsMotionConfig(corner = NewsCorner.TOP_LEFT),
                ),
            )
            MARKETS_DATA -> listOf(
                NewsOverlayItem(
                    id = idProvider(),
                    templateId = NewsTemplateId.DATA_TICKER_DESK,
                    headline = "MARKET PULSE",
                    badgeLabel = "MARKETS",
                    tickerText = "INDEX +1.4%  •  TECH +2.1%  •  ENERGY -0.3%  •  GOLD +0.8%",
                    startTimeMs = safeStart,
                    durationMs = safeDur,
                    content = NewsContentConfig(
                        tickerItems = listOf(
                            TickerItem("INDEX", "+1.4%", TrendDirection.UP),
                            TickerItem("TECH", "+2.1%", TrendDirection.UP),
                            TickerItem("ENERGY", "-0.3%", TrendDirection.DOWN),
                            TickerItem("GOLD", "+0.8%", TrendDirection.UP),
                        ),
                        tickerChipMode = true,
                    ),
                    motion = NewsMotionConfig(safeZoneLock = true),
                ),
                NewsOverlayItem(
                    id = idProvider(),
                    templateId = NewsTemplateId.STAT_PROOF_CARD,
                    headline = "+24.8%",
                    subline = "Year-over-year sector growth",
                    badgeLabel = "KEY METRIC",
                    startTimeMs = safeStart + 250L,
                    durationMs = (safeDur - 250L).coerceAtLeast(NewsOverlayItem.MIN_DURATION_MS),
                    motion = NewsMotionConfig(corner = NewsCorner.TOP_LEFT),
                ),
                NewsOverlayItem(
                    id = idProvider(),
                    templateId = NewsTemplateId.LIVE_BUG_CLOCK,
                    headline = "MARKETS",
                    subline = "EXCHANGE",
                    badgeLabel = "LIVE",
                    startTimeMs = safeStart,
                    durationMs = safeDur,
                    content = NewsContentConfig(locationLabel = "EXCHANGE", showLiveDot = true),
                    motion = NewsMotionConfig(corner = NewsCorner.TOP_RIGHT),
                ),
            )
            INVESTIGATIVE -> listOf(
                NewsOverlayItem(
                    id = idProvider(),
                    templateId = NewsTemplateId.SOURCE_ARCHIVE_HUD,
                    headline = "PUBLIC RECORD ARCHIVE",
                    subline = "Verified primary document",
                    badgeLabel = "ARCHIVE",
                    startTimeMs = safeStart,
                    durationMs = safeDur,
                    content = NewsContentConfig(yearTag = "2026", archiveScanlines = true),
                    motion = NewsMotionConfig(corner = NewsCorner.TOP_LEFT),
                ),
                NewsOverlayItem(
                    id = idProvider(),
                    templateId = NewsTemplateId.EDITORIAL_QUOTE_CARD,
                    headline = "“The primary evidence tells a much clearer story.”",
                    subline = "Investigation Report • Documented Record",
                    badgeLabel = "EXCERPT",
                    startTimeMs = safeStart + 200L,
                    durationMs = (safeDur - 200L).coerceAtLeast(NewsOverlayItem.MIN_DURATION_MS),
                ),
                NewsOverlayItem(
                    id = idProvider(),
                    templateId = NewsTemplateId.SPEAKER_LOWER_THIRD,
                    headline = "Lead Investigator",
                    subline = "Special Documentary Unit",
                    badgeLabel = "REPORT",
                    startTimeMs = safeStart + 400L,
                    durationMs = (safeDur - 400L).coerceAtLeast(NewsOverlayItem.MIN_DURATION_MS),
                ),
            )
        }
        return rawItems.map { it.withBrandPreset(brand) }
    }
}

object NewsOverlayLayout {
    private const val ENTER_EXIT_MS: Long = 400L
    private const val HIGHLIGHT_SWEEP_MS: Long = 900L
    private const val EDITORIAL_FIRST_LINE_DELAY_MS: Float = 180f
    private const val EDITORIAL_SWEEP_MS: Float = 750f
    private const val EDITORIAL_MAX_LINES: Int = 3

    fun evaluateAnimation(item: NewsOverlayItem, timeMs: Long): NewsAnimState {
        val start = item.startTimeMs.coerceAtLeast(0L)
        val duration = item.durationMs.coerceAtLeast(NewsOverlayItem.MIN_DURATION_MS)
        val end = TimelineSanitizer.saturatingAdd(start, duration)
        if (timeMs < start || timeMs > end) {
            return NewsAnimState(false, 0f, 0f, 0f, 0f, 0f, true)
        }
        val elapsedMs = (timeMs - start).coerceAtLeast(0L)
        val remainingMs = (end - timeMs).coerceAtLeast(0L)
        val speed = if (item.motion.animationSpeed.isFinite()) item.motion.animationSpeed.coerceIn(0.4f, 2.5f) else 1f
        val baseEnterExit = (ENTER_EXIT_MS / speed).toLong().coerceAtLeast(120L)
        val enterExit = minOf(baseEnterExit, duration / 3L).coerceAtLeast(1L)
        val enterT = if (item.motion.inOutStyle == NewsMotionStyle.NONE) 1f else (elapsedMs.toFloat() / enterExit.toFloat()).coerceIn(0f, 1f)
        val exitT = if (item.motion.inOutStyle == NewsMotionStyle.NONE) 1f else (remainingMs.toFloat() / enterExit.toFloat()).coerceIn(0f, 1f)
        val alpha = minOf(MotionCurves.easeOutCubic(enterT), MotionCurves.easeOutCubic(exitT))
        val normalizedProgress = (elapsedMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        val highlightProgress = when (item.templateId) {
            NewsTemplateId.EDITORIAL_QUOTE_CARD, NewsTemplateId.ARTICLE_PUSH_IN_25D -> {
                val staggerMs = item.motion.lineStaggerMs.coerceIn(0L, 1_000L).toFloat()
                val sweepDurMs = (EDITORIAL_SWEEP_MS / speed).coerceAtLeast(250f)
                val totalMs = (EDITORIAL_MAX_LINES - 1) * staggerMs + sweepDurMs
                MotionCurves.easeOutCubic(((elapsedMs.toFloat() - EDITORIAL_FIRST_LINE_DELAY_MS) / totalMs).coerceIn(0f, 1f))
            }
            NewsTemplateId.CALLOUT_ANNOTATOR -> {
                val sweepStart = if (item.motion.inOutStyle == NewsMotionStyle.NONE) 0L else enterExit / 3L
                val sweepDur = (HIGHLIGHT_SWEEP_MS / speed).toFloat().coerceAtLeast(250f)
                MotionCurves.easeOutCubic(((elapsedMs - sweepStart).toFloat() / sweepDur).coerceIn(0f, 1f))
            }
            else -> 1f
        }
        val hasContinuousMotion = when (item.templateId) {
            NewsTemplateId.BREAKING_DESK_16_9,
            NewsTemplateId.DATA_TICKER_DESK,
            NewsTemplateId.BREAKING_SHORTS_9_16,
            NewsTemplateId.STINGER_WIPE,
            NewsTemplateId.ARTICLE_PUSH_IN_25D,
            NewsTemplateId.TIMELINE_SCRUBBER,
            NewsTemplateId.SOURCE_ARCHIVE_HUD,
            NewsTemplateId.DUAL_BOX_SPLIT,
            NewsTemplateId.L_BAR_STUDIO_FRAME -> true
            NewsTemplateId.LIVE_BUG_CLOCK -> item.content.showLiveDot || item.content.clockMode != NewsClockMode.OFF
            NewsTemplateId.STAT_PROOF_CARD -> elapsedMs < 700L
            else -> false
        }
        val inHoldWindow = elapsedMs >= enterExit && remainingMs >= enterExit && highlightProgress >= 1f
        return NewsAnimState(alpha > 0.005f, alpha, alpha, highlightProgress, elapsedMs / 1_000f, normalizedProgress, !hasContinuousMotion && inHoldWindow)
    }

    fun shouldSuppressOverlay(item: NewsOverlayItem, isPortrait: Boolean, captionsActive: Boolean): Boolean =
        item.motion.safeZoneLock && isPortrait && captionsActive && item.templateId == NewsTemplateId.DATA_TICKER_DESK
}
