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
    const val DEMO_DURATION_US: Long = 12_000_000L

    fun buildDemoCaptionDocument(
        projectId: String,
        templateId: CaptionTemplateId,
        transparentBackground: Boolean = false,
        fontScale: Float = 1.0f,
    ): CaptionDocument {
        val lineDefs = listOf(
            Triple("qa_l0", 300_000L, listOf("if", "you", "get", "out", "of", "bed")),
            Triple("qa_l1", 3_200_000L, listOf("my", "little", "dark", "age")),
            Triple("qa_l2", 6_100_000L, listOf("take", "my", "picture", "now")),
            Triple("qa_l3", 9_000_000L, listOf("girl", "i'm", "beggin'", "you")),
        )
        val allWords = mutableListOf<WordTiming>()
        val lines = mutableListOf<CaptionLine>()
        var wordCounter = 0

        for ((lineId, lineStartUs, tokens) in lineDefs) {
            val lineSpanUs = 2_700_000L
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
            id = "timeline_controls",
            title = "Timeline Play/Pause Button & Touch Pinch-Zoom",
            category = "Editor",
        ),
        QaChecklistItem(
            id = "news_studio",
            title = "News Studio Lower-Thirds & Ticker Overlays",
            category = "Overlays",
        ),
        QaChecklistItem(
            id = "color_luts",
            title = "Color Grading & Viral LUT Presets",
            category = "Visuals",
        ),
        QaChecklistItem(
            id = "audio_voiceover",
            title = "Audio Tracks, Voiceover & Silence Cut",
            category = "Audio",
        ),
        QaChecklistItem(
            id = "keyframes_transform",
            title = "Keyframes, Transform, Crop & Freeze Frame",
            category = "Editor",
        ),
        QaChecklistItem(
            id = "project_templates",
            title = "Project Templates & Save-as-Template Flow",
            category = "Templates",
        ),
    )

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
