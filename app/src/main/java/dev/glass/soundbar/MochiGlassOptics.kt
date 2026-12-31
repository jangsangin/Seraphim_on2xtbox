// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0
//
// Personal build only. Ported from mochi-compose effect/glass/engine (LiquidRecipe.kt and LiquidUniforms.kt), whose notices
// say the optics come from https://liquid.refract.im/launch/, published there with the author's
// permission and without an open-source license. Do not publish this file or an APK built with it.

package dev.glass.soundbar

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

private val FaceDark = floatArrayOf(1.23633f, -0.2146f, -0.02156f, 0.125f, -0.06378f, 1.08594f, -0.02168f, 0.125f, -0.06384f, -0.21448f, 1.27832f, 0.125f)
private val FaceLight = floatArrayOf(0.86328f, -0.32617f, -0.03284f, 0.52002f, -0.09692f, 0.63379f, -0.03296f, 0.52002f, -0.09698f, -0.32617f, 0.92725f, 0.52002f)
private val BleedDark = floatArrayOf(0.86719f, -0.44702f, -0.04504f, 0.125f, -0.13281f, 0.55322f, -0.04514f, 0.125f, -0.13293f, -0.44702f, 0.95508f, 0.125f)
private val BleedLight = floatArrayOf(0.96631f, -0.78662f, -0.07935f, 0.8999f, -0.23389f, 0.41333f, -0.07947f, 0.8999f, -0.23389f, -0.78662f, 1.12012f, 0.8999f)
private val HighlightMatrix = floatArrayOf(1.1201f, -0.18945f, -0.018997f, 0.14709f, -0.056305f, 0.9873f, -0.019104f, 0.14709f, -0.056305f, -0.18933f, 1.1572f, 0.14709f)

private fun saturate(s: Float, gain: Float, offset: Float): FloatArray {
    val weights = floatArrayOf(0.2126f, 0.7152f, 0.0722f)
    return FloatArray(12) { i ->
        val row = i / 4
        val column = i % 4
        if (column == 3) offset else gain * (weights[column] * (1f - s) + if (row == column) s else 0f)
    }
}

private val FaceThickLight = saturate(1.8f, 0.25f * 1.1f, 0.75f * 0.96f)
private val FaceThickDark = saturate(1.5f, 0.3f, 32f / 255f)

// Not from mochi: keeps more of the backdrop colour, for the strength setting.
private val FaceClearLight = saturate(1.7f, 0.85f, 0.2f)
private val FaceClearDark = saturate(1.5f, 1.2f, 0.045f)

/** The user's glass sliders, translated for this engine. The defaults change nothing. */
internal data class MochiLook(
    /** 0 keeps the material's veil, 1 removes it. */
    val clarity: Float = 0f,
    /** Blur of the glass itself in dp, or null for the engine's own choice. */
    val blur: Float? = null,
    val refraction: Float = 1f,
    val bevel: Float = 1f,
    val dispersion: Float = 0f,
    val saturation: Float = 1f,
    val brightness: Float = 1f,
    val contrast: Float = 1f,
    val rim: Float = 1f,
    val rimWidth: Float = 1f,
    /** Tinted-window film, 0 to 1. */
    val film: Float = 0f,
    /** Blurs what the edge bends in as much as the rest, for surfaces on a blurred screen. */
    val softEdge: Boolean = false,
) {
    /** Measured on ColorOS 17 screenshots: 0.57 of the wallpaper plus 0.05 in dark mode, slightly more in light mode. */
    fun dimmedLikeDrawer(night: Boolean): MochiLook {
        val lift = if (night) 0.05f else 0.055f
        val gain = if (night) 0.57f else 0.62f
        return dimmed(gain, lift)
    }

    /**
     * The overview covers its wallpaper with a plain colour that the button's backdrop lacks. Without a known
     * colour this uses 0.70 plus 0.078, measured on a ColorOS 17 screenshot.
     */
    fun coveredBy(scrimArgb: Int): MochiLook {
        val alpha = (scrimArgb ushr 24) / 255f
        // The overview also takes some colour out of the wallpaper.
        val muted = copy(saturation = saturation * 0.8f)
        if (alpha <= 0f) return muted.dimmed(0.70f, 0.078f)
        val luma = (0.2126f * (scrimArgb shr 16 and 0xFF) + 0.7152f * (scrimArgb shr 8 and 0xFF) + 0.0722f * (scrimArgb and 0xFF)) / 255f
        return muted.dimmed(1f - alpha, alpha * luma)
    }

    /** Turns every colour c into gain * c + lift. */
    private fun dimmed(gain: Float, lift: Float): MochiLook {
        val flat = (1f - 2f * lift).let { if (kotlin.math.abs(it) < 0.05f) 0.05f else it }
        return copy(brightness = brightness * gain / flat, contrast = contrast * flat)
    }

    fun toned(saturation: Float, brightness: Float): MochiLook {
        val veil = 1f - clarity.coerceIn(0f, 1f)
        return copy(
            saturation = this.saturation * (1f + (saturation - 1f) * veil),
            brightness = this.brightness * (1f + (brightness - 1f) * veil),
        )
    }

    companion object {
        /**
         * How much veil the user asked for: 0 is none, 1 the regular material, 2 the thickest.
         * [veilAlpha] is the regular veil that a custom overlay opacity is measured against.
         */
        fun veilLevel(p: GlassOpticalParams, opacityScale: Float, veilAlpha: Float): Float {
            if (!p.customTint) return (opacityScale * p.tintAlphaScale).coerceIn(0f, 2f)
            val base = veilAlpha.coerceIn(0.05f, 0.9f)
            val alpha = p.tintAlphaScale
            return if (alpha <= base) alpha / base else 1f + ((alpha - base) / (0.95f - base)).coerceIn(0f, 1f)
        }

        fun of(p: GlassOpticalParams, veilLevel: Float) = MochiLook(
            clarity = (1f - veilLevel).coerceIn(0f, 1f),
            blur = if (p.customBlur) p.blurRadius * 0.4f else null,
            refraction = p.refractionScale,
            bevel = p.bevelScale / GlassOpticalParams.DEFAULT.bevelScale,
            dispersion = p.dispersionScale,
            saturation = p.saturationScale,
            brightness = p.depthOrBrightness,
            contrast = 0.5f + 0.5f * p.glowOrContrast,
            rim = p.rimScale,
            rimWidth = p.rimWidthScale,
        )
    }
}

/** One glass surface. Lengths are dp except [scale], which is backdrop texels per dp. */
internal data class MochiGlassInput(
    val width: Float,
    val height: Float,
    val radius: Float,
    val density: Float,
    val dark: Boolean,
    /** 0 is regular glass, 1 is the thicker, more opaque one. */
    val thickness: Float,
    /** 0 is plain mochi. Up to 1 adds clearer glass, a deeper lens and a brighter edge. */
    val strength: Float,
    val tint: List<Float>,
    val amount: Float,
    /** Where the captured backdrop starts, relative to the glass. */
    val originX: Float,
    val originY: Float,
    val backWidth: Int,
    val backHeight: Int,
    val validWidth: Float,
    val validHeight: Float,
    val maxLod: Int,
    val scale: Float,
    val pressX: Float = 0f,
    val pressY: Float = 0f,
    val press: Float = 0f,
    val look: MochiLook = MochiLook(),
    /** False when only the backdrop inside the surface is known, so the lens has to look inwards. */
    val seesOutside: Boolean = true,
    /** Evens out very bright or dark backdrops, so that labels stay readable. */
    val adaptive: Boolean = false,
    /** Labels that stay white in light mode as well. */
    val lightLabels: Boolean = false,
    /** Draws a white fill as milk glass instead of a flat white surface. */
    val milky: Boolean = false,
    /** Exponent of ColorOS's smooth corner, 2 for a plain arc. 0 keeps mochi's own corner. */
    val cornerWeight: Float = 0f,
    /** Direction towards the light, as a unit vector with y pointing down. */
    val lightX: Float = LIGHT_X,
    val lightY: Float = LIGHT_Y,
) {
    companion object {
        const val LIGHT_X = -0.5547f
        const val LIGHT_Y = -0.8321f
    }
}

/** Material numbers and uniform values. Pure Kotlin, so unit tests can check them. */
internal object MochiGlassOptics {
    /** How much of the white is left at the edge and in the middle of a switched-on tile. */
    private const val MILK_EDGE = 0.82f
    private const val MILK_MIDDLE = 0.88f
    private const val SUPER_K = 1.5286649465560913f
    private const val BACKDROP_FILTER_RADIUS = 12.79688f
    private const val MAX_LOD = 6

    private fun lod(radius: Float): Float =
        if (radius <= 0f) 0f else max(0f, log2(if (radius < 2f) radius * 0.5f + 1f else radius))

    private fun edgeWeight(shortEdge: Float) = ((shortEdge - 64f) / 120f).coerceIn(0f, 0.8f)

    /** Stronger glass is clearer glass. The backdrop behind it already has the blur the user chose. */
    private fun blurRadius(thickness: Float, strength: Float = 0f) =
        (8f - 6f * strength.coerceIn(0f, 1f)) + 8f * thickness.coerceIn(0f, 1f)

    /** How many half-size backdrop levels the widest blur needs. */
    fun maxLod(shortEdge: Float, thickness: Float, scale: Float, blur: Float? = null): Int {
        var need = max(lod((blur ?: blurRadius(thickness)) * scale), lod(BACKDROP_FILTER_RADIUS * scale) + 1f)
        if (edgeWeight(shortEdge) > 0f) need = max(need, lod(0.28f * shortEdge * scale))
        return ceil(need).toInt().coerceIn(1, MAX_LOD)
    }

    /** How far outside the glass the lens looks, in dp. */
    fun reach(shortEdge: Float, refraction: Float = 1f): Float =
        (max(shortEdge / 4f, 16f) + 20f).coerceAtMost(56f) * refraction.coerceIn(1f, 1.6f)

    fun atlasWidth(width: Int, maxLod: Int): Int = max(width, width - (width shr maxLod) + 2 * (maxLod - 1))

    fun atlasHeight(height: Int): Int = height + 2 + (height shr 1)

    /**
     * One side of a surface's texture. A surface that never changes size gets exactly what it needs. One that does
     * keeps its texture while that fits and is at least half used, and otherwise gets some room to grow. The renderer
     * drops and allocates a texture for each new size, which is too slow for every frame of a growing window.
     */
    fun textureSize(needed: Int, kept: Int): Int = when {
        kept == 0 -> needed
        needed <= kept && needed * 2 > kept -> kept
        else -> (needed + TEXTURE_STEP - 1) / TEXTURE_STEP * TEXTURE_STEP
    }

    private const val TEXTURE_STEP = 256

    fun uniforms(g: MochiGlassInput): Map<String, FloatArray> {
        val h = min(g.width, g.height)
        val hw = g.width / 2f
        val hh = g.height / 2f
        val dark = g.dark
        val a0 = edgeWeight(h)
        val full = h > 64f
        val t = g.thickness.coerceIn(0f, 1f)
        val regular = if (dark) FaceDark else FaceLight
        val thick = if (dark) FaceThickDark else FaceThickLight
        val boost = g.strength.coerceIn(0f, 1f)
        // Plain differences in strength are hard to see, so the upper part of the range rises faster.
        val deep = boost * boost
        val clear = if (dark) FaceClearDark else FaceClearLight
        // Light surfaces carry dark text, so they keep more of their white veil.
        val clearing = if (dark) boost else boost * 0.5f
        val look = g.look
        val clarity = look.clarity.coerceIn(0f, 1f)
        val veil = 1f - clarity
        val face = FloatArray(12) {
            // At full strength a dark surface loses its grey lift and shows the backdrop as it is.
            val lift = if (dark && it % 4 == 3) 0.045f * deep else 0f
            val base = regular[it] + (clear[it] - regular[it]) * clearing - lift
            val material = base + (thick[it] - base) * t
            // The clearest glass shows the backdrop exactly as it is.
            val plain = if (it / 4 == it % 4) 1f else 0f
            material * veil + plain * clarity
        }
        grade(face, look)
        val bleed = if (dark) BleedDark else BleedLight
        val radius = g.radius.coerceIn(0f, h / 2f)
        val corner = if (radius <= 0f) floatArrayOf(0.01f, 1f, 1f) else {
            val big = radius * SUPER_K
            floatArrayOf(
                radius,
                ((big - hw) / (big - radius)).coerceIn(0f, 1f),
                ((big - hh) / (big - radius)).coerceIn(0f, 1f),
            )
        }
        val top = g.maxLod.toFloat()
        fun level(raw: Float): FloatArray {
            val value = raw.coerceIn(0f, top)
            val low = floor(value)
            val size = 2f.pow(-low)
            return floatArrayOf(low, value - low, size, size * 0.5f)
        }
        val filterLod = lod(BACKDROP_FILTER_RADIUS * g.scale)
        val tintAlpha = g.tint[3].coerceIn(0f, 1f)
        val out = LinkedHashMap<String, FloatArray>()
        fun put(name: String, vararg values: Float) { out[name] = values }
        fun rows(prefix: String, m: FloatArray) {
            for (i in 0..2) out[prefix + i] = m.copyOfRange(i * 4, i * 4 + 4)
        }
        put("uCount", 1f)
        out["uEl"] = FloatArray(48).also { it[0] = hw; it[1] = hh; it[2] = hw; it[3] = hh }
        out["uElR"] = FloatArray(48).also { corner.copyInto(it); it[3] = g.cornerWeight }
        rows("uFace", face)
        put("uLumaComp", veil * if (dark) (0.4f + (h - 64f) / 160f).coerceIn(0.4f, 0.65f) else 0.06f)
        put("uLane0", 0f, 0f)
        put(
            "uValid",
            min(g.backWidth - 0.5f, max(0.5f, floor(g.validWidth) - 0.5f)),
            min(g.backHeight - 0.5f, max(0.5f, floor(g.validHeight) - 0.5f)),
        )
        put("uBackSize", g.backWidth.toFloat(), g.backHeight.toFloat())
        put("uBackOrigin", g.originX, g.originY)
        put("uBackScale", g.scale)
        put("uMaxLod", top)
        put("uCap", 0f, 0f, 0f, 0f)
        put("uCapOn", 0f)
        put("uUnderTint", 0f, 0f, 0f, 0f)

        put("uInnerAmt", -min(h / 2f, 60f) * g.amount * look.refraction.coerceAtMost(1f))
        put("uInnerInvH", 1f / min(20f, h / 4f))
        put("uOuterAmt", if (g.seesOutside) max(h / 4f, 16f) * g.amount else 0f)
        put("uOuterInvH", 1f / max(h / 5f, 16f))
        // Without an outside there is nothing for the second lens to add.
        put("uRefrOpacity", if (g.seesOutside) 0.6f else 0f)
        put("uBlurRadius", (look.blur ?: (blurRadius(t, boost) * veil + 1f * clarity)) * g.scale)
        put("uBlurAlpha", a0, a0 / 2f, a0 / 2f - 0.5f, -0.5f)
        put("uBlurDist", -h / 2f, -1f, 0f, 0f)
        put("uBleedAmt", if (g.seesOutside) 0.35f * h else -0.35f * h)
        put("uBleedInvH", 1f / (0.35f * h))
        out["uBleedLod"] = level(lod(0.28f * h * g.scale))
        put("uBleedOpacity", if (!full) 0f else veil * if (dark) a0 else 0.625f * a0)
        if (dark) put("uBleedDarken", -1f, 1f) else put("uBleedDarken", 1f, 0f)
        rows("uBleed", bleed)
        val soft = veil * (1f - 0.85f * boost * (1f - t))
        put("uBF", filterLod * 0.25f, if (dark) 0.8999f * soft else 0f, if (dark) 0f else 0.8999f * soft, 0.5f * soft)
        out["uBFLod"] = level(filterLod)
        put("uBFEnabled", if (soft > 0.01f) 1f else 0f)

        put("uDensity", g.density)
        put("uFinishOrigin", 0f, 0f)
        put("uFinishW", g.width * g.density)
        put("uFinishH", g.height * g.density)
        // The view clips at its own edges, so an outer shadow would show up as dark square corners.
        put("uShInvR", 1f)
        put("uShOpacity", 0f)
        put("uRingOpacity", if (full) 0.06f * g.amount * veil else 0f)
        put("uClampLimit", if (dark) 1.12993f else 1.03106f)
        put("uHL", 1f)
        rows("uHLM", HighlightMatrix)
        put("uHLOval", 0.5f)
        put("uTintA", tintAlpha)
        val milk = g.milky && tintAlpha > 0.5f && min(g.tint[0], min(g.tint[1], g.tint[2])) > 0.9f
        put("uMilk", if (milk) 1f else 0f, MILK_EDGE, MILK_MIDDLE, min(h * 0.2f, 14f))
        // mochi grows light tints by half a dp. The view would cut that flat at its edges.
        put("uTintGrow", 0f)
        out["uTintOn"] = FloatArray(12).also { it[0] = 1f }
        rows("uTM", if (tintAlpha > 0f) tintMatrix(g.tint[0], g.tint[1], g.tint[2], dark) else FloatArray(12))
        if (g.press > 0.002f) {
            put("uPr", 0.5f * g.press, 0.525f * g.press, g.pressX, g.pressY)
            put("uPrS", max(0.675f * h, 0.01f))
            put("uPrIdx", 0f)
            put("uPrEl", hw, hh, hw, hh)
            put("uPrElR", corner[0], corner[1], corner[2], 0f)
        } else {
            put("uPr", 0f, 0f, 0f, 0f)
            put("uPrS", 1f)
            put("uPrIdx", -1f)
            put("uPrEl", 0f, 0f, 0f, 0f)
            put("uPrElR", 0f, 0f, 0f, 0f)
        }
        put("uFade", 1f)
        put("uBoost", boost * g.amount)
        put(
            "uBand",
            (min(h * 0.17f, 6f + 6f * boost) * look.bevel).coerceIn(1.5f, max(h * 0.5f, 1.5f)),
            (if (g.seesOutside) reach(h) - 2f else -0.45f * h) * (0.25f + 0.75f * deep) * look.refraction * g.amount,
            1.06f + 0.08f * deep,
            0.02f,
        )
        put("uBody", (0.32f * deep * look.refraction * g.amount).coerceIn(0f, 0.45f))
        val blurred = lod((look.blur ?: 1f) * g.scale)
        put("uLeastBlur", if (look.softEdge) (look.blur ?: 1f) * g.scale else 0f)
        put("uBandLod", if (look.softEdge) max(0.5f, blurred - 0.3f) else 0.5f)
        put("uFilm", 0.8f * look.film.coerceIn(0f, 1f))
        put("uLight", g.lightX, g.lightY)
        put("uAdapt", if (!g.adaptive) 0f else if (dark || g.lightLabels) 1f else 2f)
        put("uRim", look.rim, look.rimWidth.coerceAtLeast(0.2f), 0.09f * deep + 0.3f * look.dispersion)
        return out
    }

    /** Applies saturation, brightness and contrast to a colour matrix of three rows. */
    private fun grade(m: FloatArray, look: MochiLook) {
        val weights = floatArrayOf(0.2126f, 0.7152f, 0.0722f)
        val gain = look.brightness * look.contrast
        for (row in 0..2) {
            val at = row * 4
            val sum = m[at] + m[at + 1] + m[at + 2]
            for (i in 0..2) m[at + i] = gain * (look.saturation * m[at + i] + (1f - look.saturation) * sum * weights[i])
            m[at + 3] = gain * m[at + 3] + 0.5f * (1f - look.contrast)
        }
    }

    private fun tintMatrix(r: Float, g: Float, b: Float, darkVariant: Boolean): FloatArray {
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val l = (mx + mn) / 2f
        if (mx - mn < 3.4527e-4f) {
            val cb = l + (1f - l) * 0.8f
            val cd = 0.2f * l
            val k = 0.25f / cb / (1f - cd)
            val o = (1f - (1f - 0.75f * l) / cb) / (1f - cd)
            return floatArrayOf(k, 0f, 0f, o, 0f, k, 0f, o, 0f, 0f, k, o)
        }
        val d = mx - mn
        val s = if (l > 0.5f) d / (2f - mx - mn) else d / (mx + mn)
        var h = when (mx) {
            r -> (g - b) / d + (if (g < b) 6f else 0f)
            g -> (b - r) / d + 2f
            else -> (r - g) / d + 4f
        }
        h /= 6f
        val c = floatArrayOf(r, g, b)
        val a: FloatArray
        val bb: FloatArray
        val b0: Float
        val b1: Float
        if (darkVariant) {
            a = c
            bb = hsl(h, 0.95f * s, 1.1f * l)
            b0 = 0.15f
            b1 = 0.75f
        } else {
            a = hsl(h, 1.2f * s, 0.6f * l)
            bb = c
            b0 = 0.15f
            b1 = 1f
        }
        val w = floatArrayOf(0.2126f, 0.7152f, 0.0722f)
        val out = FloatArray(12)
        for (i in 0..2) {
            val k = (bb[i] - a[i]) / (b1 - b0)
            out[i * 4] = k * w[0]
            out[i * 4 + 1] = k * w[1]
            out[i * 4 + 2] = k * w[2]
            out[i * 4 + 3] = a[i] - k * b0
        }
        return out
    }

    private fun hsl(h: Float, s: Float, l: Float): FloatArray {
        val q = if (l < 0.5f) l * (1f + s) else l + s - l * s
        val p = 2f * l - q
        fun f(t0: Float): Float {
            val t = t0 - floor(t0)
            val v = when {
                t < 1f / 6f -> p + (q - p) * 6f * t
                t < 0.5f -> q
                t < 2f / 3f -> p + (q - p) * (2f / 3f - t) * 6f
                else -> p
            }
            return v.coerceIn(0f, 1f)
        }
        return floatArrayOf(f(h + 1f / 3f), f(h), f(h - 1f / 3f))
    }
}
