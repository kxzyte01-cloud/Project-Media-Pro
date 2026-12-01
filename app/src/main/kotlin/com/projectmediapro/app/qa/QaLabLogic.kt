package com.projectmediapro.app.qa

import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionLine
import com.projectmediapro.feature.captions.CaptionStyle
import com.projectmediapro.feature.captions.CaptionTemplateId
import com.projectmediapro.feature.captions.LyricsPresetRegistry
import com.projectmediapro.feature.captions.WordTiming
import java.util.Locale

enum class QaFeatureStatus(val label: String) {
    UNTESTED("Untested"),
    PASS("Pass"),
    NEEDS_FIX("Issue"),
}

data class QaChecklistItem(
    val id: String,
    val title: String,
    val category: String,
    val status: QaFeatureStatus = QaFeatureStatus.UNTESTED,
    val note: String = "",
)

object QaLabDefaults {
    const val SECRET_TAP_THRESHOLD: Int = 5
    const val DEMO_DURATION_US: Long = 16_000_000L

    fun buildDemoCaptionDocument(
        projectId: String,
        templateId: CaptionTemplateId,
        transparentBackground: Boolean = false,
        fontScale: Float = 1.0f,
    ): CaptionDocument {
        val lineDefs = listOf(
            Triple("qa_l0", 300_000L, listOf("if", "you", "get", "out", "of", "bed")),
            Triple("qa_l1", 4_200_000L, listOf("my", "little", "dark", "age")),
            Triple("qa_l2", 8_200_000L, listOf("take", "my", "picture", "now")),
            Triple("qa_l3", 12_200_000L, listOf("girl", "i'm", "beggin'", "you")),
        )
        val allWords = mutableListOf<WordTiming>()
        val lines = mutableListOf<CaptionLine>()
        var wordCounter = 0

        for ((lineId, lineStartUs, tokens) in lineDefs) {
            val lineSpanUs = 3_400_000L
            val stepUs = lineSpanUs / tokens.size.toLong()
            val lineWords = tokens.mapIndexed { idx, token ->
                val startUs = lineStartUs + idx * stepUs
                val endUs = if (idx == tokens.lastIndex) {
                    lineStartUs + lineSpanUs
                } else {
                    startUs + stepUs
                }
                wordCounter++
                WordTiming(
                    id = "qa_w$wordCounter",
                    text = token,
                    startUs = startUs,
                    endUs = endUs,
                )
            }
            allWords.addAll(lineWords)
            lines.add(
                CaptionLine(
                    id = lineId,
                    words = lineWords,
                    startUs = lineStartUs,
                    endUs = lineStartUs + lineSpanUs,
                ),
            )
        }

        val style = CaptionStyle.default()
            .withTemplate(templateId)
            .copy(
                transparentBackground = transparentBackground,
                fontSizeScale = fontScale,
            )

        return CaptionDocument(
            projectId = projectId,
            rawWords = allWords,
            lines = lines,
            presetId = LyricsPresetRegistry.MELODIC_ID,
            style = style,
        )
    }

    fun defaultChecklist(): List<QaChecklistItem> = listOf(
        QaChecklistItem(
            id = "viral_6_templates",
            title = "6 New Viral Lyric Templates (Monitor, POV, IDE, Acid, Wine, Mauve)",
            category = "Lyrics",
        ),
        QaChecklistItem(
            id = "legacy_14_templates",
            title = "14 Existing Lyric Templates & Transparent BG Toggle",
            category = "Lyrics",
        ),
        QaChecklistItem(
            id = "lyrics_export",
            title = "Lyrics Appear in Exported MP4 (Preview/Export Parity)",
            category = "Export",
        ),
        QaChecklistItem(
            id = "color_luts",
            title = "Color Grading Before/After (Clip 1 Original vs Clip 2 Cinema)",
            category = "Visuals",
        ),
        QaChecklistItem(
            id = "motion_optical_flow",
            title = "Motion Blur / Optical Flow & Zoom Keyframe (Clip 3)",
            category = "Visuals",
        ),
        QaChecklistItem(
            id = "beat_sync_reactive",
            title = "Beat Sync Markers & Sound-Reactive Pulse (Clip 3)",
            category = "Visuals",
        ),
        QaChecklistItem(
            id = "muffled_audio_sweep",
            title = "Muffled Audio Sweep & Demo Beat Music (0:08–0:13 Underwater)",
            category = "Audio",
        ),
        QaChecklistItem(
            id = "news_studio",
            title = "News Studio Lower-Third & Ticker Overlay (Clip 4)",
            category = "Overlays",
        ),
        QaChecklistItem(
            id = "pip_chroma_overlay",
            title = "PiP Image Overlay & Green-Screen Chroma Key Swatch (Clip 4)",
            category = "Overlays",
        ),
        QaChecklistItem(
            id = "timeline_controls",
            title = "Timeline Play/Pause, Scrubbing & Audio Sync",
            category = "Editor",
        ),
        QaChecklistItem(
            id = "audio_voiceover",
            title = "Audio Tracks, Voiceover & Silence Cut",
            category = "Audio",
        ),
        QaChecklistItem(
            id = "project_templates",
            title = "Project Templates & Save-as-Template Flow",
            category = "Templates",
        ),
    )

    fun serializeChecklist(items: List<QaChecklistItem>): String =
        items.joinToString(separator = "\n") { item ->
            val safeNote = item.note
                .replace("\r", "")
                .replace("\n", "\\n")
                .replace("|", "/")
            "${item.id}|${item.status.name}|$safeNote"
        }

    fun deserializeChecklist(
        raw: String?,
        defaults: List<QaChecklistItem> = defaultChecklist(),
    ): List<QaChecklistItem> {
        if (raw.isNullOrBlank()) return defaults
        val savedById = mutableMapOf<String, Pair<QaFeatureStatus, String>>()
        for (line in raw.lineSequence()) {
            val parts = line.split("|", limit = 3)
            if (parts.size < 2) continue
            val id = parts[0].trim()
            val status = QaFeatureStatus.entries.firstOrNull { it.name == parts[1].trim() }
                ?: QaFeatureStatus.UNTESTED
            val note = if (parts.size >= 3) parts[2].replace("\\n", "\n") else ""
            if (id.isNotEmpty()) {
                savedById[id] = status to note
            }
        }
        return defaults.map { base ->
            val saved = savedById[base.id]
            if (saved != null) base.copy(status = saved.first, note = saved.second) else base
        }
    }

    fun formatTimecode(timeUs: Long): String {
        val clampedMs = (timeUs.coerceAtLeast(0L) / 1_000L)
        val totalSec = clampedMs / 1_000L
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        val centis = (clampedMs % 1_000L) / 10L
        return String.format(Locale.US, "%02d:%02d.%02d", mins, secs, centis)
    }

    fun formatFeedbackReport(
        appVersion: String,
        items: List<QaChecklistItem>,
        activeTemplate: CaptionTemplateId,
        transparentBg: Boolean,
    ): String {
        val passCount = items.count { it.status == QaFeatureStatus.PASS }
        val issueCount = items.count { it.status == QaFeatureStatus.NEEDS_FIX }
        val untestedCount = items.count { it.status == QaFeatureStatus.UNTESTED }

        val sb = StringBuilder()
        sb.appendLine("# Project Media Pro — QA Lab Feedback")
        sb.appendLine("Version: $appVersion | Stage Template: ${activeTemplate.name} | Transparent BG: $transparentBg")
        sb.appendLine("Summary: $passCount Pass, $issueCount Issue, $untestedCount Untested")
        sb.appendLine()
        for (item in items) {
            val tag = when (item.status) {
                QaFeatureStatus.PASS -> "[PASS]"
                QaFeatureStatus.NEEDS_FIX -> "[ISSUE]"
                QaFeatureStatus.UNTESTED -> "[UNTESTED]"
            }
            sb.append("- ").append(tag).append(" (").append(item.category).append(") ").append(item.title)
            val trimmedNote = item.note.trim()
            if (trimmedNote.isNotEmpty()) {
                sb.append(" — ").append(trimmedNote)
            }
            sb.appendLine()
        }
        return sb.toString().trimEnd()
    }
}
