package com.projectmediapro.feature.captions

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/* ================= MICROSECOND -> MILLISECOND EXTENSIONS FOR CANONICAL MODELS ================= */

internal val CaptionWord.startMs: Long
    get() = startUs / 1_000L

internal val CaptionWord.endMs: Long
    get() = endUs / 1_000L

internal val CaptionLine.startMs: Long
    get() = startTimeUs / 1_000L

internal val CaptionLine.endMs: Long
    get() = endTimeUs / 1_000L

/* ================= 3 PACING MODES (LyricsPacingPreset ids) ================= */

enum class LyricsPacingMode(
    val entryFraction: Float,
    val exitFraction: Float,
    val overshoot: Float,
    val bloomMul: Float,
    val shakeAmp: Float,
    val animRateMul: Float,
) {
    MELODIC(0.48f, 0.24f, 0.01f, 1.55f, 0.000f, 0.55f),
    SPEECH(0.22f, 0.10f, 0.05f, 1.00f, 0.005f, 1.00f),
    FAST(0.08f, 0.04f, 0.12f, 0.85f, 0.028f, 2.10f);

    companion object {
        const val MUSIC_SLOW_ID = LyricsPresetRegistry.MUSIC_SLOW_ID
        const val SPEECH_ID = LyricsPresetRegistry.SPEECH_ID
        const val MUSIC_FAST_ID = LyricsPresetRegistry.MUSIC_FAST_ID

        fun fromId(id: String?): LyricsPacingMode = when (id) {
            MUSIC_SLOW_ID -> MELODIC
            MUSIC_FAST_ID -> FAST
            else -> SPEECH
        }
    }
}

/* ================= SYNC-COUPLED ANIMATION LAW ================= */

object SyncMath {
    fun clamp01(v: Float): Float = if (v.isNaN()) 0f else v.coerceIn(0f, 1f)
    fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
    fun speed(s: Float): Float = if (s.isFinite()) s.coerceIn(0.25f, 4f) else 1f

    fun wordDur(w: CaptionWord): Float = max(60f, (w.endMs - w.startMs).toFloat())
    fun lineDur(l: CaptionLine): Float = max(120f, (l.endMs - l.startMs).toFloat())
    fun wordProgress(pos: Long, w: CaptionWord): Float = clamp01((pos - w.startMs) / wordDur(w))
    fun lineProgress(pos: Long, l: CaptionLine): Float = clamp01((pos - l.startMs) / lineDur(l))

    fun entryMs(wordDur: Float, m: LyricsPacingMode, speed: Float): Float {
        val sp = speed(speed)
        return (wordDur * m.entryFraction).coerceIn(30f / sp, 260f / sp)
    }

    fun exitMs(lineDur: Float, m: LyricsPacingMode, speed: Float): Float {
        val sp = speed(speed)
        return (lineDur * m.exitFraction).coerceIn(40f / sp, 240f / sp)
    }

    fun exitFade(pos: Long, l: CaptionLine, m: LyricsPacingMode, speed: Float): Float =
        clamp01((l.endMs - pos) / exitMs(lineDur(l), m, speed))

    /** Ambient phase derived strictly from sync-shifted media time and playback speed. */
    fun effSec(pos: Long, speed: Float): Float = pos / 1000f * speed

    fun easeOutCubic(t: Float): Float {
        val inv = 1f - clamp01(t)
        return 1f - inv * inv * inv
    }

    fun easeOutQuart(t: Float): Float {
        val inv = 1f - clamp01(t)
        return 1f - inv * inv * inv * inv
    }

    fun easeOutExpo(t: Float): Float =
        if (t >= 1f) 1f else 1f - 2.0.pow(-10.0 * clamp01(t).toDouble()).toFloat()

    fun smoothstep(t: Float): Float {
        val x = clamp01(t)
        return x * x * (3f - 2f * x)
    }

    fun easeInOutCubic(t: Float): Float {
        val x = clamp01(t)
        return if (x < 0.5f) {
            4f * x * x * x
        } else {
            1f - (-2.0 * x + 2.0).pow(3.0).toFloat() / 2f
        }
    }

    /** 0.82 -> 1.05 -> 1.00 entrance pop from normalized progress. */
    fun popScale(p: Float): Float {
        val t = clamp01(p)
        return if (t < 0.6f) {
            lerp(0.82f, 1.05f, easeOutCubic(t / 0.6f))
        } else {
            lerp(1.05f, 1.00f, (t - 0.6f) / 0.4f)
        }
    }

    /** Analytical damped spring step-response — deterministic on seek (no per-frame integration). */
    fun damped(t: Float, overshoot: Float): Float {
        val x = clamp01(t)
        val w = 6f + overshoot * 40f
        val raw = 1f - exp(-5.5f * x) * cos(w * x)
        return lerp(raw, 1f, smoothstep(x))
    }

    fun slam(pos: Long, startMs: Long, window: Float): Float =
        sin(Math.PI.toFloat() * clamp01((pos - startMs) / max(1f, window)))
}

/* ================= DETERMINISTIC HASH / RNG (bake & layout time only) ================= */

object HashRand {
    private const val GOLD = -0x61c8864680b583ebL // 0x9E3779B97F4A7C15
    private const val MUL_A = -0x40a7b892e31b1a47L // 0xBF58476D1CE4E5B9
    private const val MUL_B = -0x6b2fb644ecceee15L // 0x94D049BB133111EB

    fun mix(seed: Long): Long {
        var z = seed + GOLD
        z = (z xor (z ushr 30)) * MUL_A
        z = (z xor (z ushr 27)) * MUL_B
        return z xor (z ushr 31)
    }

    fun f01(seed: Long): Float = (mix(seed) ushr 40).toFloat() / 16777216f

    fun mod(seed: Long, bound: Int): Int {
        if (bound <= 1) return 0
        return ((mix(seed) ushr 1) % bound.toLong()).toInt()
    }
}

class SeededRand(seed: Long) {
    private var s = seed
    fun next(): Float {
        s += -0x61c8864680b583ebL
        return HashRand.f01(s)
    }

    fun range(a: Float, b: Float): Float = a + (b - a) * next()
}

/* ================= COLOR HELPERS ================= */

fun lerpColor(a: Int, b: Int, t: Float): Int {
    val k = SyncMath.clamp01(t)
    val i = 1f - k
    return Color.argb(
        (Color.alpha(a) * i + Color.alpha(b) * k).toInt(),
        (Color.red(a) * i + Color.red(b) * k).toInt(),
        (Color.green(a) * i + Color.green(b) * k).toInt(),
        (Color.blue(a) * i + Color.blue(b) * k).toInt(),
    )
}

fun alphaOf(color: Int, a: Float): Int =
    (color and 0x00FFFFFF) or ((SyncMath.clamp01(a) * 255f).toInt() shl 24)

/* ================= OFFSCREEN LAYER (pre-allocated, recycled on resize) ================= */

class OffscreenLayer {
    var bitmap: Bitmap? = null
        private set
    var canvas: Canvas? = null
        private set

    fun ensure(w: Int, h: Int): Canvas {
        val safeW = max(1, w)
        val safeH = max(1, h)
        val existingBmp = bitmap
        val existingCanvas = canvas
        if (existingBmp != null && !existingBmp.isRecycled && existingCanvas != null &&
            existingBmp.width == safeW && existingBmp.height == safeH
        ) {
            return existingCanvas
        }
        if (existingBmp != null && !existingBmp.isRecycled) {
            existingBmp.recycle()
        }
        val nb = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        bitmap = nb
        val c = Canvas(nb)
        canvas = c
        return c
    }

    fun clear() {
        canvas?.drawColor(0, PorterDuff.Mode.CLEAR)
    }

    fun release() {
        val existing = bitmap
        if (existing != null && !existing.isRecycled) {
            existing.recycle()
        }
        bitmap = null
        canvas = null
    }
}

/* ================= MESH GRID (pre-allocated verts + normalized uv) ================= */

class MeshGrid(val cols: Int, val rows: Int) {
    val verts = FloatArray((cols + 1) * (rows + 1) * 2)
    val aux = FloatArray(verts.size)
    val uv = FloatArray(verts.size)

    init {
        var k = 0
        for (j in 0..rows) {
            val v = j.toFloat() / rows * 2f - 1f
            for (i in 0..cols) {
                uv[k] = i.toFloat() / cols * 2f - 1f
                uv[k + 1] = v
                k += 2
            }
        }
    }
}

/* ================= PRE-BAKED PROCEDURAL TEXTURES ================= */

object Textures {
    fun grainTile(size: Int, seed: Long, warm: Boolean): Bitmap {
        val safeSize = max(2, size)
        val bmp = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val px = IntArray(safeSize * safeSize)
        for (i in px.indices) {
            val n = (HashRand.f01(seed + i) * 90f + 90f).toInt()
            px[i] = if (warm) {
                Color.argb(255, (n + 12).coerceAtMost(255), n, (n - 14).coerceAtLeast(0))
            } else {
                Color.argb(255, n, n, n)
            }
        }
        bmp.setPixels(px, 0, safeSize, 0, 0, safeSize, safeSize)
        return bmp
    }

    fun speckleTile(size: Int, seed: Long, color: Int, density: Float): Bitmap {
        val safeSize = max(2, size)
        val bmp = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = SeededRand(seed)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val n = (safeSize * safeSize * density / 100f).toInt()
        for (i in 0 until n) {
            p.color = alphaOf(color, r.range(0.25f, 0.85f))
            c.drawCircle(r.range(0f, safeSize.toFloat()), r.range(0f, safeSize.toFloat()), r.range(0.5f, 1.6f), p)
        }
        return bmp
    }

    /** White-on-transparent erosion mask for DST_OUT: dust + 4-7 jagged vertical cracks + edge chatter. */
    fun grungeMask(w: Int, h: Int, seed: Long): Bitmap {
        val safeW = max(1, w)
        val safeH = max(1, h)
        val bmp = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = SeededRand(seed)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE
        for (i in 0 until 620) {
            p.alpha = r.range(70f, 210f).toInt()
            c.drawCircle(r.range(0f, safeW.toFloat()), r.range(0f, safeH.toFloat()), r.range(0.6f, 2.4f), p)
        }
        p.style = Paint.Style.STROKE
        p.alpha = 235
        val path = Path()
        val cracks = 4 + (HashRand.f01(seed + 7) * 4f).toInt()
        for (k in 0 until cracks) {
            path.reset()
            var x = r.range(safeW * 0.08f, safeW * 0.92f)
            var y = 0f
            path.moveTo(x, y)
            while (y < safeH) {
                y += r.range(safeH * 0.06f, safeH * 0.16f)
                x += r.range(-safeW * 0.02f, safeW * 0.02f)
                path.lineTo(x, y)
            }
            p.strokeWidth = r.range(1f, 2.6f)
            c.drawPath(path, p)
        }
        p.style = Paint.Style.FILL
        for (i in 0 until 90) {
            p.alpha = r.range(90f, 200f).toInt()
            val y = r.range(0f, safeH.toFloat())
            val x = r.range(0f, safeW.toFloat())
            c.drawRect(x, y, x + r.range(3f, 14f), y + r.range(1f, 2.5f), p)
        }
        return bmp
    }

    /** Soft bottom-heavy mist erosion strip (DST_OUT at low alpha). */
    fun erosionStrip(w: Int, h: Int, seed: Long): Bitmap {
        val safeW = max(1, w)
        val safeH = max(1, h)
        val bmp = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = SeededRand(seed)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.maskFilter = BlurMaskFilter(max(1f, safeH * 0.18f), BlurMaskFilter.Blur.NORMAL)
        p.color = Color.WHITE
        for (i in 0 until 70) {
            p.alpha = r.range(40f, 120f).toInt()
            c.drawCircle(
                r.range(0f, safeW.toFloat()),
                r.range(safeH * 0.55f, safeH.toFloat()),
                r.range(safeH * 0.06f, safeH * 0.2f),
                p,
            )
        }
        return bmp
    }
}

/* ================= TEXT FIT (no allocation, single proportional pass) ================= */

object TextFit {
    fun fit(p: Paint, text: String, maxW: Float, size: Float): Float {
        p.textSize = max(1f, size)
        val w = p.measureText(text)
        if (w > maxW && w > 0f) {
            p.textSize = max(1f, size * maxW / w)
        }
        return p.textSize
    }
}

/* ================= BASE TEMPLATE ================= */

abstract class BaseLyricTemplate {
    protected var vw = 0
    protected var vh = 0

    /** Density-independent unit: identical frames on every device/export resolution. */
    protected var u = 1f
    private var kA = Long.MIN_VALUE
    private var kB = Long.MIN_VALUE
    private var kC = -1L
    private var kTextHash = 0

    protected fun ensureViewport(w: Int, h: Int): Boolean {
        if (w == vw && h == vh) return false
        vw = w
        vh = h
        u = min(w, h) / 360f
        onSize(w, h)
        return true
    }

    protected open fun onSize(w: Int, h: Int) {}

    protected fun lineChanged(line: CaptionLine?): Boolean {
        val a = line?.startTimeUs ?: -1L
        val b = line?.endTimeUs ?: -1L
        val c = (line?.words?.size ?: 0).toLong()
        val h = line?.text?.hashCode() ?: 0
        if (a == kA && b == kB && c == kC && h == kTextHash) return false
        kA = a
        kB = b
        kC = c
        kTextHash = h
        return true
    }

    protected fun resetBaseState() {
        vw = 0
        vh = 0
        u = 1f
        kA = Long.MIN_VALUE
        kB = Long.MIN_VALUE
        kC = -1L
        kTextHash = 0
    }

    abstract fun release()
}
