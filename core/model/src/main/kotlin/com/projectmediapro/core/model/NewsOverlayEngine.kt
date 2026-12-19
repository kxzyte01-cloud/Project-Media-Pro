package com.projectmediapro.core.model

object NewsOverlayEngine {
    fun addAll(project: Project, items: List<NewsOverlayItem>): Project {
        if (items.isEmpty()) return project
        val sanitized = items.map(::sanitize)
        return project.copy(newsOverlays = project.newsOverlays + sanitized)
    }

    fun add(project: Project, item: NewsOverlayItem): Project = project.copy(newsOverlays = project.newsOverlays + sanitize(item))
    fun update(project: Project, item: NewsOverlayItem): Project {
        if (project.newsOverlays.none { it.id == item.id }) return project
        val sanitized = sanitize(item)
        return project.copy(newsOverlays = project.newsOverlays.map { existing -> if (existing.id == sanitized.id) sanitized else existing })
    }
    fun remove(project: Project, overlayId: String): Project {
        if (project.newsOverlays.none { it.id == overlayId }) return project
        return project.copy(newsOverlays = project.newsOverlays.filterNot { it.id == overlayId })
    }
    fun applyBrandPresetToAll(project: Project, preset: NewsBrandPreset): Project {
        if (project.newsOverlays.isEmpty()) return project
        return project.copy(newsOverlays = project.newsOverlays.map { it.withBrandPreset(preset) })
    }
    private fun sanitize(item: NewsOverlayItem): NewsOverlayItem {
        val maxDur = if (item.templateId == NewsTemplateId.STINGER_WIPE) {
            NewsOverlayItem.STINGER_MAX_DURATION_MS
        } else {
            NewsOverlayItem.MAX_DURATION_MS
        }
        return item.copy(
            headline = item.headline.trim().take(180), subline = item.subline.trim().take(180),
            badgeLabel = item.badgeLabel.trim().take(48), tickerText = item.tickerText.trim().take(400),
            startTimeMs = item.startTimeMs.coerceAtLeast(0L),
            durationMs = item.durationMs.coerceIn(NewsOverlayItem.MIN_DURATION_MS, maxDur),
        )
    }
}
