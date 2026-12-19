package com.projectmediapro.app.playback.effects

import com.projectmediapro.app.data.media.StoredCubeLut
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Compact 17x17x17 built-in studio 3D LUT pack (`19.6 KB` RGBA strip atlas per LUT, zero APK
 * asset bloat, 100% offline, deterministic).
 *
 * Includes three looks inspired by `gtg-color-grading` (CC0-1.0,
 * https://github.com/darkyboys/gtg-color-grading): Teal & Orange, Selective Warm Desaturator,
 * and Cool Cinema Highlights, plus three classic film-print studio LUTs.
 */
object BuiltInCubeLutPack {

    const val LUT_SIZE: Int = 17

    const val ID_GTG_TEAL_ORANGE: String = "builtin_gtg_teal_orange"
    const val ID_GTG_WARM_SELECT: String = "builtin_gtg_warm_select"
    const val ID_GTG_COOL_CINEMA: String = "builtin_gtg_cool_cinema"
    const val ID_PRINT_2383: String = "builtin_print_2383"
    const val ID_CINEMA_ETERNA: String = "builtin_cinema_eterna"
    const val ID_BLEACH_BYPASS: String = "builtin_bleach_bypass"

    private data class Descriptor(
        val id: String,
        val title: String,
        val transform: (r: Float, g: Float, b: Float, out: FloatArray) -> Unit,
    )

    private val descriptors: List<Descriptor> = listOf(
        Descriptor(ID_GTG_TEAL_ORANGE, "GTG Teal & Orange", ::transformGtgTealOrange),
        Descriptor(ID_GTG_WARM_SELECT, "GTG Warm Select", ::transformGtgWarmSelect),
        Descriptor(ID_GTG_COOL_CINEMA, "GTG Cool Cinema", ::transformGtgCoolCinema),
        Descriptor(ID_PRINT_2383, "Print 2383", ::transformPrint2383),
        Descriptor(ID_CINEMA_ETERNA, "Cinema Eterna", ::transformCinemaEterna),
        Descriptor(ID_BLEACH_BYPASS, "Bleach Bypass", ::transformBleachBypass),
    )

    private val descriptorById: Map<String, Descriptor> = descriptors.associateBy { it.id }

    fun listBuiltIns(): List<StoredCubeLut> = descriptors.map { desc ->
        StoredCubeLut(
            id = desc.id,
            title = desc.title,
            size = LUT_SIZE,
            isBuiltIn = true,
        )
    }

    fun isBuiltInId(id: String): Boolean = descriptorById.containsKey(id)

    fun loadBuiltIn(id: String): CubeLutData? {
        val desc = descriptorById[id] ?: return null
        return synthesizeLut(desc)
    }

    private fun synthesizeLut(desc: Descriptor): CubeLutData {
        val n = LUT_SIZE
        val width = n * n
        val rgba = ByteArray(width * n * 4)
        val invMax = 1f / (n - 1).toFloat()
        val rgbOut = FloatArray(3)
        for (b in 0 until n) {
            val bf = b * invMax
            for (g in 0 until n) {
                val gf = g * invMax
                val rowOffset = g * width
                for (r in 0 until n) {
                    val rf = r * invMax
                    desc.transform(rf, gf, bf, rgbOut)
                    val outR = (sanitize01(rgbOut[0]) * 255f).roundToInt().coerceIn(0, 255)
                    val outG = (sanitize01(rgbOut[1]) * 255f).roundToInt().coerceIn(0, 255)
                    val outB = (sanitize01(rgbOut[2]) * 255f).roundToInt().coerceIn(0, 255)
                    val px = (rowOffset + b * n + r) * 4
                    rgba[px] = outR.toByte()
                    rgba[px + 1] = outG.toByte()
                    rgba[px + 2] = outB.toByte()
                    rgba[px + 3] = 0xFF.toByte()
                }
            }
        }
        return CubeLutData(title = desc.title, size = n, rgbaBytes = rgba)
    }

    /**
     * GTG Color Science look: teal shadows, warm skin-tone protection & golden highlights,
     * plus gentle soft-light S-curve contrast.
     */
    private fun transformGtgTealOrange(r: Float, g: Float, b: Float, out: FloatArray) {
        val luma = rec709Luma(r, g, b)
        val shadowWeight = (1f - smoothstep(0.05f, 0.58f, luma))
        val highWeight = smoothstep(0.38f, 0.92f, luma)
        val midWeight = (4f * luma * (1f - luma)).coerceIn(0f, 1f)

        // Subtle soft-light contrast S-curve
        var cr = mix(r, softLightChannel(r, r), 0.28f)
        var cg = mix(g, softLightChannel(g, g), 0.28f)
        var cb = mix(b, softLightChannel(b, b), 0.28f)

        // Teal shadow split + warm golden highlight/midtone push
        cr += highWeight * 0.075f + midWeight * 0.025f - shadowWeight * 0.055f
        cg += shadowWeight * 0.022f + highWeight * 0.018f
        cb += shadowWeight * 0.075f - highWeight * 0.065f - midWeight * 0.020f

        // Gentle cinematic saturation lift
        val l2 = rec709Luma(cr, cg, cb)
        out[0] = mix(l2, cr, 1.12f)
        out[1] = mix(l2, cg, 1.10f)
        out[2] = mix(l2, cb, 1.12f)
    }

    /**
     * GTG Color Science Desaturator look: retains warm hues (reds, oranges, skin tones, golds)
     * while smoothly desaturating cool blues, greens, cyans, and magentas.
     */
    private fun transformGtgWarmSelect(r: Float, g: Float, b: Float, out: FloatArray) {
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val chroma = maxC - minC
        val hueDeg = computeHueDegrees(r, g, b, maxC, chroma)

        // Warm hue band centered around 24 deg (red-orange-gold: ~340..68 deg)
        val distFromWarm = angularDistanceDegrees(hueDeg, 24f)
        val warmMask = 1f - smoothstep(26f, 68f, distFromWarm)
        val chromaGate = smoothstep(0.03f, 0.14f, chroma)
        val keepSat = mix(0.14f, 1.08f, warmMask * chromaGate)

        val luma = rec709Luma(r, g, b)
        var cr = mix(luma, r, keepSat)
        var cg = mix(luma, g, keepSat)
        var cb = mix(luma, b, keepSat)

        // Subtle filmic S-curve for crisp monochrome backdrop
        cr = mix(cr, sCurve(cr, 0.18f), 0.7f)
        cg = mix(cg, sCurve(cg, 0.18f), 0.7f)
        cb = mix(cb, sCurve(cb, 0.18f), 0.7f)

        out[0] = cr
        out[1] = cg
        out[2] = cb
    }

    /**
     * GTG Color Science v2 look: teal/orange foundation with a cool, rainy ARRI-like highlight
     * tint and crisp shadow separation.
     */
    private fun transformGtgCoolCinema(r: Float, g: Float, b: Float, out: FloatArray) {
        transformGtgTealOrange(r, g, b, out)
        val cr = out[0]
        val cg = out[1]
        val cb = out[2]
        val luma = rec709Luma(cr, cg, cb)
        val highWeight = smoothstep(0.45f, 0.96f, luma)

        // Cool ARRI-like highlight roll-off (reduces warm cast in upper highlights)
        out[0] = cr - highWeight * 0.090f
        out[1] = cg + highWeight * 0.012f
        out[2] = cb + highWeight * 0.130f
    }

    /**
     * Classic 2383 cinema print curve: deep matte shadow floor, rich shadow contrast,
     * warm filmic highlights, and cyan-tinted blues.
     */
    private fun transformPrint2383(r: Float, g: Float, b: Float, out: FloatArray) {
        var cr = sCurve(r, 0.30f)
        var cg = sCurve(g, 0.28f)
        var cb = sCurve(b, 0.26f)

        // Lift true black floor slightly like optical print stock
        cr = cr * 0.96f + 0.020f
        cg = cg * 0.96f + 0.022f
        cb = cb * 0.95f + 0.028f

        val luma = rec709Luma(cr, cg, cb)
        val highW = smoothstep(0.50f, 0.95f, luma)
        cr += highW * 0.045f
        cg += highW * 0.015f
        cb -= highW * 0.035f

        val l2 = rec709Luma(cr, cg, cb)
        out[0] = mix(l2, cr, 1.08f)
        out[1] = mix(l2, cg, 1.05f)
        out[2] = mix(l2, cb, 1.06f)
    }

    /**
     * Cinema Eterna look: soft highlight roll-off, gentle low contrast, and muted emerald greens.
     */
    private fun transformCinemaEterna(r: Float, g: Float, b: Float, out: FloatArray) {
        // Compress highlights smoothly and lift deep shadows
        var cr = r.coerceIn(0f, 1f).pow(0.94f) * 0.90f + 0.045f
        var cg = g.coerceIn(0f, 1f).pow(0.95f) * 0.90f + 0.048f
        var cb = b.coerceIn(0f, 1f).pow(0.96f) * 0.90f + 0.052f

        val luma = rec709Luma(cr, cg, cb)
        // Gentle desaturation for understated documentary look
        cr = mix(luma, cr, 0.84f)
        cg = mix(luma, cg, 0.82f)
        cb = mix(luma, cb, 0.86f)

        out[0] = cr
        out[1] = cg
        out[2] = cb
    }

    /**
     * Bleach Bypass look: high-contrast silver-retention with desaturated midtones and
     * cool metallic highlights.
     */
    private fun transformBleachBypass(r: Float, g: Float, b: Float, out: FloatArray) {
        val luma = rec709Luma(r, g, b)
        val desatR = mix(luma, r, 0.42f)
        val desatG = mix(luma, g, 0.42f)
        val desatB = mix(luma, b, 0.46f)

        // Overlay-style silver contrast boost
        val cr = mix(desatR, softLightChannel(desatR, luma), 0.72f)
        val cg = mix(desatG, softLightChannel(desatG, luma), 0.72f)
        val cb = mix(desatB, softLightChannel(desatB, luma), 0.72f)

        val highW = smoothstep(0.55f, 1.0f, luma)
        out[0] = sCurve(cr, 0.34f) - highW * 0.015f
        out[1] = sCurve(cg, 0.34f) + highW * 0.005f
        out[2] = sCurve(cb, 0.34f) + highW * 0.030f
    }

    private fun rec709Luma(r: Float, g: Float, b: Float): Float =
        0.2126f * r + 0.7152f * g + 0.0722f * b

    private fun softLightChannel(base: Float, blend: Float): Float {
        val b = base.coerceIn(0f, 1f)
        val s = blend.coerceIn(0f, 1f)
        return if (s <= 0.5f) {
            2f * b * s + b * b * (1f - 2f * s)
        } else {
            kotlin.math.sqrt(b) * (2f * s - 1f) + 2f * b * (1f - s)
        }
    }

    private fun sCurve(x: Float, strength: Float): Float {
        val v = x.coerceIn(0f, 1f)
        val smooth = v * v * (3f - 2f * v)
        return mix(v, smooth, strength.coerceIn(0f, 1f))
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val span = edge1 - edge0
        if (span <= 1e-6f) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / span).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun computeHueDegrees(r: Float, g: Float, b: Float, maxC: Float, chroma: Float): Float {
        if (chroma <= 1e-5f) return 0f
        val raw = when (maxC) {
            r -> ((g - b) / chroma) % 6f
            g -> ((b - r) / chroma) + 2f
            else -> ((r - g) / chroma) + 4f
        }
        val deg = raw * 60f
        return if (deg < 0f) deg + 360f else deg
    }

    private fun angularDistanceDegrees(a: Float, b: Float): Float {
        val diff = abs(a - b) % 360f
        return if (diff > 180f) 360f - diff else diff
    }

    private fun sanitize01(v: Float): Float = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f
}
