package com.projectmediapro.app.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.projectmediapro.core.model.ClipInAnimation
import com.projectmediapro.core.model.ClipLoopAnimation
import com.projectmediapro.core.model.ClipOutAnimation
import com.projectmediapro.core.model.ClipTransition
import com.projectmediapro.core.model.NewsPackagePreset
import com.projectmediapro.core.model.VideoFilterPreset
import com.projectmediapro.feature.captions.CaptionPresets
import com.projectmediapro.feature.captions.CaptionTemplateId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class ThumbnailKind {
    FILTER_LUT,
    TRANSITION,
    ANIMATION,
    CAPTION_STYLE,
    NEWS_PACKAGE,
}

/**
 * Pure, unit-testable visual descriptor for a preset thumbnail card.
 */
data class ThumbnailCardSpec(
    val cacheKey: String,
    val title: String,
    val kind: ThumbnailKind,
    val startColorArgb: Long,
    val endColorArgb: Long,
    val accentColorArgb: Long,
    val badgeText: String = "",
)

/**
 * Pure catalog mapping every filter/LUT, transition, clip animation, caption style, and news
 * package preset to a deterministic [ThumbnailCardSpec] with stable cache keys.
 */
object EditorThumbnailCatalog {

    fun forFilter(preset: VideoFilterPreset): ThumbnailCardSpec {
        val (c1, c2, acc) = when (preset) {
            VideoFilterPreset.NONE -> Triple(0xFF334155L, 0xFF1E293BL, 0xFF94A3B8L)
            VideoFilterPreset.VIVID -> Triple(0xFF0284C7L, 0xFFDB2777L, 0xFFFDE047L)
            VideoFilterPreset.CINEMA -> Triple(0xFF0F2942L, 0xFF5C3A21L, 0xFFF59E0BL)
            VideoFilterPreset.WARM -> Triple(0xFF7C2D12L, 0xFFCA8A04L, 0xFFFDE047L)
            VideoFilterPreset.COOL -> Triple(0xFF0C4A6EL, 0xFF1E3A8AL, 0xFF38BDF8L)
            VideoFilterPreset.BW -> Triple(0xFF1F2937L, 0xFF6B7280L, 0xFFF3F4F6L)
            VideoFilterPreset.NOIR_PUNCH -> Triple(0xFF090D16L, 0xFF374151L, 0xFFE5E7EBL)
            VideoFilterPreset.VINTAGE -> Triple(0xFF57402AL, 0xFF854D0EL, 0xFFFDE68AL)
            VideoFilterPreset.CYBER_NEON -> Triple(0xFF3B0764L, 0xFF0EA5E9L, 0xFFF472B6L)
            else -> {
                val h = preset.name.hashCode()
                val r = 40 + ((h ushr 16) and 0x7F)
                val g = 40 + ((h ushr 8) and 0x7F)
                val b = 50 + (h and 0x7F)
                val c1v = (0xFFL shl 24) or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
                val c2v = (0xFFL shl 24) or ((r / 2).toLong() shl 16) or ((g / 2 + 20).toLong() shl 8) or ((b / 2 + 40).toLong())
                Triple(c1v, c2v, 0xFF38BDF8L)
            }
        }
        return ThumbnailCardSpec(
            cacheKey = "filter:${preset.name}",
            title = preset.name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() },
            kind = ThumbnailKind.FILTER_LUT,
            startColorArgb = c1,
            endColorArgb = c2,
            accentColorArgb = acc,
        )
    }

    fun forTransition(transition: ClipTransition, label: String): ThumbnailCardSpec {
        val (c1, c2, acc) = when (transition) {
            ClipTransition.NONE -> Triple(0xFF1E293BL, 0xFF1E293BL, 0xFF64748BL)
            ClipTransition.FADE_BLACK -> Triple(0xFF334155L, 0xFF020617L, 0xFF94A3B8L)
            ClipTransition.FADE_WHITE -> Triple(0xFF475569L, 0xFFF8FAFCL, 0xFFE2E8F0L)
            else -> Triple(0xFF1E1B4BL, 0xFF0F766EL, 0xFF38BDF8L)
        }
        return ThumbnailCardSpec(
            cacheKey = "transition:${transition.name}",
            title = label,
            kind = ThumbnailKind.TRANSITION,
            startColorArgb = c1,
            endColorArgb = c2,
            accentColorArgb = acc,
            badgeText = if (transition == ClipTransition.NONE) "OFF" else "FX",
        )
    }

    fun forInAnimation(anim: ClipInAnimation, label: String): ThumbnailCardSpec = ThumbnailCardSpec(
        cacheKey = "anim_in:${anim.name}",
        title = label,
        kind = ThumbnailKind.ANIMATION,
        startColorArgb = if (anim == ClipInAnimation.NONE) 0xFF1E293BL else 0xFF1E1B4BL,
        endColorArgb = if (anim == ClipInAnimation.NONE) 0xFF0F172AL else 0xFF312E81L,
        accentColorArgb = if (anim == ClipInAnimation.NONE) 0xFF64748BL else 0xFFA78BFAL,
        badgeText = if (anim == ClipInAnimation.NONE) "—" else "IN",
    )

    fun forOutAnimation(anim: ClipOutAnimation, label: String): ThumbnailCardSpec = ThumbnailCardSpec(
        cacheKey = "anim_out:${anim.name}",
        title = label,
        kind = ThumbnailKind.ANIMATION,
        startColorArgb = if (anim == ClipOutAnimation.NONE) 0xFF1E293BL else 0xFF3B0764L,
        endColorArgb = if (anim == ClipOutAnimation.NONE) 0xFF0F172AL else 0xFF581C87L,
        accentColorArgb = if (anim == ClipOutAnimation.NONE) 0xFF64748BL else 0xFFF472B6L,
        badgeText = if (anim == ClipOutAnimation.NONE) "—" else "OUT",
    )

    fun forLoopAnimation(anim: ClipLoopAnimation, label: String): ThumbnailCardSpec = ThumbnailCardSpec(
        cacheKey = "anim_loop:${anim.name}",
        title = label,
        kind = ThumbnailKind.ANIMATION,
        startColorArgb = if (anim == ClipLoopAnimation.NONE) 0xFF1E293BL else 0xFF064E3BL,
        endColorArgb = if (anim == ClipLoopAnimation.NONE) 0xFF0F172AL else 0xFF0F766EL,
        accentColorArgb = if (anim == ClipLoopAnimation.NONE) 0xFF64748BL else 0xFF34D399L,
        badgeText = if (anim == ClipLoopAnimation.NONE) "—" else "LOOP",
    )

    fun forCaptionTemplate(templateId: CaptionTemplateId, displayName: String): ThumbnailCardSpec {
        val style = CaptionPresets.defaultStyleFor(templateId)
        return ThumbnailCardSpec(
            cacheKey = "caption:${templateId.name}",
            title = displayName,
            kind = ThumbnailKind.CAPTION_STYLE,
            startColorArgb = 0xFF0F172AL,
            endColorArgb = 0xFF1E293BL,
            accentColorArgb = style.accentColorArgb,
            badgeText = if (style.uppercase) "AA" else "Aa",
        )
    }

    fun forNewsPackage(preset: NewsPackagePreset): ThumbnailCardSpec {
        val brand = preset.resolveBrandPreset()
        return ThumbnailCardSpec(
            cacheKey = "news_pkg:${preset.name}",
            title = preset.title,
            kind = ThumbnailKind.NEWS_PACKAGE,
            startColorArgb = brand.secondaryColorArgb,
            endColorArgb = 0xFF090D16L,
            accentColorArgb = brand.primaryColorArgb,
            badgeText = "LIVE",
        )
    }
}

/**
 * Bounded off-main-thread thumbnail bitmap cache (zero external dependencies).
 */
internal object EditorThumbnailCache {
    private const val MAX_ENTRIES = 64
    private const val THUMB_W = 144
    private const val THUMB_H = 96

    private val cache = object : LruCache<String, ImageBitmap>(MAX_ENTRIES) {}

    suspend fun getOrRender(spec: ThumbnailCardSpec): ImageBitmap {
        val cached = synchronized(cache) {
            cache.get(spec.cacheKey)
        }
        if (cached != null) return cached
        val rendered = withContext(Dispatchers.Default) {
            renderThumbnailBitmap(spec).asImageBitmap()
        }
        synchronized(cache) {
            cache.put(spec.cacheKey, rendered)
        }
        return rendered
    }

    private fun renderThumbnailBitmap(spec: ThumbnailCardSpec): Bitmap {
        val bmp = Bitmap.createBitmap(THUMB_W, THUMB_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // Base gradient backdrop
        paint.shader = LinearGradient(
            0f,
            0f,
            THUMB_W.toFloat(),
            THUMB_H.toFloat(),
            spec.startColorArgb.toInt(),
            spec.endColorArgb.toInt(),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, THUMB_W.toFloat(), THUMB_H.toFloat(), paint)
        paint.shader = null

        val accentInt = spec.accentColorArgb.toInt()
        when (spec.kind) {
            ThumbnailKind.FILTER_LUT -> {
                // Stylized horizon + sun disc reflecting the color grade
                paint.color = accentInt
                paint.alpha = 210
                canvas.drawCircle(THUMB_W * 0.68f, THUMB_H * 0.34f, 16f, paint)
                paint.color = 0x55000000
                canvas.drawRect(0f, THUMB_H * 0.62f, THUMB_W.toFloat(), THUMB_H.toFloat(), paint)
            }
            ThumbnailKind.TRANSITION -> {
                // Diagonal split representing clip A -> clip B transition
                paint.color = accentInt
                paint.strokeWidth = 4f
                canvas.drawLine(THUMB_W * 0.35f, THUMB_H.toFloat(), THUMB_W * 0.65f, 0f, paint)
                paint.style = Paint.Style.FILL
                paint.alpha = 70
                canvas.drawRect(THUMB_W * 0.52f, 0f, THUMB_W.toFloat(), THUMB_H.toFloat(), paint)
            }
            ThumbnailKind.ANIMATION -> {
                // Motion trail boxes showing entry/exit/loop path
                paint.color = accentInt
                paint.alpha = 75
                canvas.drawRoundRect(RectF(20f, 34f, 56f, 64f), 8f, 8f, paint)
                paint.alpha = 145
                canvas.drawRoundRect(RectF(44f, 26f, 84f, 62f), 8f, 8f, paint)
                paint.alpha = 240
                canvas.drawRoundRect(RectF(68f, 18f, 118f, 64f), 10f, 10f, paint)
            }
            ThumbnailKind.CAPTION_STYLE -> {
                // Styled typographic glyph + accent highlight bar
                paint.color = accentInt
                paint.alpha = 225
                canvas.drawRoundRect(RectF(24f, 62f, 120f, 76f), 6f, 6f, paint)
                paint.color = 0xFFFFFFFF.toInt()
                paint.textSize = 34f
                paint.isFakeBoldText = true
                paint.textAlign = Paint.Align.CENTER
                canvas.drawText(spec.badgeText.ifEmpty { "Aa" }, THUMB_W * 0.5f, 48f, paint)
            }
            ThumbnailKind.NEWS_PACKAGE -> {
                // Broadcast lower-third bar + live bug
                paint.color = accentInt
                canvas.drawRoundRect(RectF(12f, 12f, 48f, 28f), 4f, 4f, paint)
                canvas.drawRect(10f, 62f, THUMB_W - 10f, 84f, paint)
                paint.color = 0xFFFFFFFF.toInt()
                canvas.drawRect(16f, 69f, THUMB_W * 0.65f, 77f, paint)
            }
        }
        return bmp
    }
}

/**
 * Compact, accessible thumbnail card (>= 48dp hit target, primary border when selected,
 * off-main-thread cached preview bitmap with placeholder, zero ellipsis).
 */
@Composable
internal fun EditorThumbnailCard(
    spec: ThumbnailCardSpec,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val thumbBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = spec.cacheKey) {
        value = EditorThumbnailCache.getOrRender(spec)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        },
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            },
        ),
        modifier = modifier
            .width(86.dp)
            .defaultMinSize(minWidth = 48.dp, minHeight = 76.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "${spec.title}${if (selected) ", selected" else ""}" },
    ) {
        Column(
            modifier = Modifier.padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(spec.startColorArgb.toInt())),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = thumbBitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Text(
                text = spec.title,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
