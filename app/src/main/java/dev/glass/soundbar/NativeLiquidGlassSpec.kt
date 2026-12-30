package dev.glass.soundbar

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.log2
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.roundToInt

internal enum class LiquidGlassSurfaceRole {
    PANEL,
    SLIDER_TRACK,
    SLIDER_PROGRESS,
    BUTTON,
}


internal data class Ios27GlassSpec(
    val tintR: Float,
    val tintG: Float,
    val tintB: Float,
    val tintAlpha: Float,
    val contrast: Float,
    val refractionDp: Float,
    val bevelDp: Float,
    val brightness: Float,
    val rim: Float,
    val rimWidthDp: Float,
    val rimTail: Float,
    val rimFocus: Float,
    val rimAdded: Float,
    val menuRimSide: Float,
    val menuRimCorner: Float,
    val menuRimFlat: Float,
    val menuRimShine: Float,
    val hairline: Float,
    val hairlineSide: Float,
    val dispersion: Float = 0f,
)

/** Color response only. Lens geometry and blur are independent of the tint slider. */
internal data class Ios27TintTierProfile(
    val veilR: Float,
    val veilG: Float,
    val veilB: Float,
    val veilAlpha: Float,
    val blackVeilAlpha: Float? = null,
) {
    // Match the shader's broad backdrop response. A dark glyph on paper should
    // retain the paper's veil instead of triggering the black-field response.
    fun alphaForBackdrop(luma: Float): Float {
        val black = blackVeilAlpha ?: return veilAlpha
        val t = (luma / 0.65f).coerceIn(0f, 1f)
        return black + (veilAlpha - black) * t * t * (3f - 2f * t)
    }
}

internal enum class GlassOpticalPreset(val key: String) {
    DEFAULT("default"),
    CUSTOM("custom"),
    ;

    companion object {
        const val SAVED_PREFIX = "saved:"

        fun fromKey(key: String?): GlassOpticalPreset =
            entries.firstOrNull { it.key == key } ?: DEFAULT

        fun normalizeKey(key: String?): String = when {
            key == DEFAULT.key || key == CUSTOM.key -> key
            key != null && key.startsWith(SAVED_PREFIX) && key.length > SAVED_PREFIX.length -> key
            else -> DEFAULT.key
        }

        fun savedId(key: String?): String? =
            if (key != null && key.startsWith(SAVED_PREFIX) && key.length > SAVED_PREFIX.length) {
                key.removePrefix(SAVED_PREFIX)
            } else {
                null
            }
    }
}

internal data class SavedGlassPreset(
    val id: String,
    val name: String,
    val params: GlassOpticalParams,
) {
    val presetKey: String get() = "${GlassOpticalPreset.SAVED_PREFIX}$id"

    companion object {
        private fun escape(text: String): String = buildString(text.length) {
            text.forEach { ch ->
                when (ch) {
                    '%' -> append("%25")
                    '|' -> append("%7C")
                    '\n' -> append("%0A")
                    '\r' -> append("%0D")
                    else -> append(ch)
                }
            }
        }

        private fun unescape(text: String): String {
            val out = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                if (text[i] == '%' && i + 2 < text.length) {
                    val code = text.substring(i + 1, i + 3).toIntOrNull(16)
                    if (code != null) {
                        out.append(code.toChar())
                        i += 3
                        continue
                    }
                }
                out.append(text[i])
                i++
            }
            return out.toString()
        }

        fun encodeList(presets: List<SavedGlassPreset>): String =
            presets.joinToString("\n") { p ->
                "${escape(p.id)}|${escape(p.name)}|${p.params.clamped().encode()}"
            }

        fun decodeList(raw: String?): List<SavedGlassPreset> {
            if (raw.isNullOrBlank()) return emptyList()
            return raw.split('\n').mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                val firstSep = line.indexOf('|')
                val secondSep = if (firstSep >= 0) line.indexOf('|', firstSep + 1) else -1
                if (firstSep <= 0 || secondSep <= firstSep + 1) return@mapNotNull null
                val id = unescape(line.substring(0, firstSep)).trim()
                val name = unescape(line.substring(firstSep + 1, secondSep)).trim()
                if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
                val params = GlassOpticalParams.decode(line.substring(secondSep + 1))
                SavedGlassPreset(id = id, name = name, params = params)
            }
        }
    }
}

/** Older presets store relative multipliers. Explicit overrides store the final slider values. */
internal data class GlassOpticalParams(
    val blurRadius: Int = 20,
    val refractionScale: Float = 1f,
    val bevelScale: Float = 1.6f,
    val dispersionScale: Float = 0f,
    val saturationScale: Float = 1f,
    val tintAlphaScale: Float = 1f,
    val rimScale: Float = 1f,
    val rimWidthScale: Float = 1f,
    val depthOrBrightness: Float = 1f, // iOS 27: brightness gain
    val glowOrContrast: Float = 1f,    // iOS 27: contrast scale
    val customBlur: Boolean = false,
    val customTint: Boolean = false,
    // Global switches resolved by PanelSettings. They are not stored in presets.
    val continuousCorners: Boolean = false,
    val mochiEngine: Boolean = false,
    val mochiStrength: Float = 0f,
    val mochiAdaptive: Boolean = false,
    val mochiTiltLight: Boolean = false,
    val mochiMaterialize: Boolean = false,
    val mochiDarkTint: Float = 0f,
) {
    val overridesOuterTintSlider: Boolean get() = customBlur || customTint
    fun resetBlur() = copy(blurRadius = DEFAULT.blurRadius, customBlur = false)
    // Presets store the slider fraction. Every glass renderer shares the same 100% baseline.
    val effectiveSaturation: Float get() = 1.45f * saturationScale

    fun linkedTint() = copy(tintAlphaScale = 1f, customTint = false)

    // The shader otherwise adds extra opacity on high-contrast backgrounds.
    fun adaptiveTintContrast(night: Boolean): Float =
        if (customTint) 0f else (if (night) 0.06f else 0.12f) * glowOrContrast

    fun resolveBlur(style: LiquidGlassStyle = LiquidGlassStyle.IOS27, level: Float): GlassOpticalParams {
        val radius = if (customBlur) blurRadius.coerceIn(1, 80) else LiquidGlassParams.linkedBlurRadius(level)
        return if (radius == blurRadius) this else copy(blurRadius = radius)
    }

    fun resolvedTintAlpha(baseAlpha: Float): Float =
        (if (customTint) tintAlphaScale else baseAlpha * tintAlphaScale).coerceIn(0f, 0.95f)

    fun clamped(): GlassOpticalParams = copy(
        blurRadius = blurRadius.coerceIn(1, 80),
        refractionScale = refractionScale.coerceIn(0f, 2f),
        bevelScale = bevelScale.coerceIn(0.3f, 3f),
        dispersionScale = dispersionScale.coerceIn(0f, 1.5f),
        saturationScale = saturationScale.coerceIn(0.5f, 1.8f),
        tintAlphaScale = tintAlphaScale.coerceIn(0f, if (customTint) 0.95f else 2f),
        rimScale = rimScale.coerceIn(0f, 2f),
        rimWidthScale = rimWidthScale.coerceIn(0.4f, 2.2f),
        depthOrBrightness = depthOrBrightness.coerceIn(0f, 2f),
        glowOrContrast = glowOrContrast.coerceIn(0f, 2f),
    )

    fun encode(): String = listOf(
        "blurRadius=$blurRadius",
        "refract=$refractionScale",
        "bevel=$bevelScale",
        "disp=$dispersionScale",
        "sat=$saturationScale",
        "tint=$tintAlphaScale",
        "rim=$rimScale",
        "rimW=$rimWidthScale",
        "db=$depthOrBrightness",
        "gc=$glowOrContrast",
        "customBlur=${if (customBlur) 1 else 0}",
        "customTint=${if (customTint) 1 else 0}",
    ).joinToString(",")

    companion object {
        val DEFAULT = GlassOpticalParams()

        fun decode(raw: String?): GlassOpticalParams {
            if (raw.isNullOrBlank()) return DEFAULT
            var blur = DEFAULT.blurRadius
            var refract = 1f
            var bevel = 1f
            var disp = 1f
            var sat = 1f
            var tint = 1f
            var rim = 1f
            var rimW = 1f
            var db = 1f
            var gc = 1f
            var customBlur = false
            var customTint = false
            raw.split(',').forEach { token ->
                val eq = token.indexOf('=')
                if (eq <= 0) return@forEach
                val k = token.substring(0, eq).trim()
                val v = token.substring(eq + 1).trim().toFloatOrNull() ?: return@forEach
                if (!v.isFinite()) return@forEach
                when (k) {
                    // Legacy presets used a multiplier. Migrate against the notification baseline.
                    "blur" -> blur = (20f * v.coerceIn(0f, 2.5f)).roundToInt()
                    "blurRadius" -> blur = v.roundToInt()
                    "refract" -> refract = v
                    "bevel" -> bevel = v
                    "disp" -> disp = v
                    "sat" -> sat = v
                    "tint" -> tint = v
                    "rim" -> rim = v
                    "rimW" -> rimW = v
                    "db" -> db = v
                    "gc" -> gc = v
                    "customBlur" -> customBlur = v == 1f
                    "customTint" -> customTint = v == 1f
                }
            }
            return GlassOpticalParams(
                blur, refract, bevel, disp, sat, tint, rim, rimW, db, gc, customBlur, customTint,
            ).clamped()
        }
    }
}

/** Pure parameters and iOS 26 / iOS 27 optical profiles for SystemUI Liquid Glass surfaces. */
internal object LiquidGlassParams {
    const val UNIFIED_SYSTEM_UI_RADIUS_DP = 28f

    // Circular fit to the folder outline in the 3.5x reference (~82 px).
    private const val LAUNCHER_RADIUS_DP = 23.35f

    // OplusPreviewBackground passes these drawable types to BlurBaseFactory.
    private const val FOLDER_2X2 = 1
    const val FOLDER_1X1 = 2
    private const val FOLDER_1X2 = 15
    private const val FOLDER_2X1 = 16

    fun launcherRole(type: Int?, shortDp: Float): LiquidGlassSurfaceRole = when (type) {
        FOLDER_2X2, FOLDER_1X2, FOLDER_2X1 -> LiquidGlassSurfaceRole.PANEL
        FOLDER_1X1 -> LiquidGlassSurfaceRole.BUTTON
        else -> if (shortDp <= 64f) LiquidGlassSurfaceRole.BUTTON else LiquidGlassSurfaceRole.PANEL
    }

    fun launcherCornerRadius(
        width: Float,
        height: Float,
        density: Float,
        nativeRadius: Float? = null,
        radiusDp: Int = 0,
    ): Float {
        val safeDensity = density.coerceAtLeast(1f)
        val radius = if (radiusDp > 0) {
            radiusDp.toFloat() * safeDensity
        } else {
            nativeRadius ?: (LAUNCHER_RADIUS_DP * safeDensity)
        }
        return radius.coerceIn(0f, min(width, height).coerceAtLeast(0f) * 0.5f)
    }

    /**
     * Unifies visual corner curvature across Control Center and Notification modules of
     * different sizes by applying a single absolute dp radius clamped to half the short edge,
     * while preserving circular 1x1 tiles / small round buttons and native slider tracks.
     */
    /** ColorOS uses this corner weight on its cards and dialogs. */
    const val DEFAULT_CORNER_WEIGHT = 3f

    /**
     * ColorOS describes a corner by a radius and a weight, the exponent of a superellipse. 2 is a circle, and
     * higher values fill the corner more. Returns the radius whose corner cuts off as much along the diagonal.
     * Shapes that are nearly capsules or circles keep their radius, so a tile can grow into a card smoothly.
     */
    fun visibleCornerRadius(radius: Float, weight: Float, capsule: Float): Float {
        if (radius <= 0f || capsule <= 0f || weight <= 2f) return radius.coerceIn(0f, capsule.coerceAtLeast(0f))
        val limited = radius.coerceAtMost(capsule)
        val factor = (1f - 2f.pow(-1f / weight.coerceAtMost(8f))) / (1f - 2f.pow(-0.5f))
        val round = ((limited / capsule - 0.7f) / 0.25f).coerceIn(0f, 1f)
        return limited * (factor + (1f - factor) * round)
    }

    /** Measured on stock control centre cards such as the 2x2 tiles. */
    const val STOCK_CONTROL_CENTER_RADIUS_DP = 40f

    /**
     * Exponent of the corner that ColorOS itself would draw, or 0 for mochi's own corner. That one matches stock
     * circles and capsules to within a pixel, while a superellipse would be too square. [weight] is null when
     * the surface does not say, and 1 stands for a plain arc.
     */
    fun stockCornerExponent(weight: Float?, radius: Float, width: Float, height: Float): Float = when {
        radius >= min(width, height) * 0.485f -> 0f
        weight == null -> DEFAULT_CORNER_WEIGHT
        else -> weight.coerceIn(2f, 8f)
    }

    fun unifiedSystemUiCornerRadius(
        role: LiquidGlassSurfaceRole,
        width: Float,
        height: Float,
        density: Float,
        radiusDp: Int = 0,
    ): Float? {
        if (role == LiquidGlassSurfaceRole.SLIDER_TRACK || role == LiquidGlassSurfaceRole.SLIDER_PROGRESS) {
            return null
        }
        val safeDensity = density.coerceAtLeast(1f)
        val shortEdge = min(width, height)
        if (shortEdge <= 0f) return null
        val capsule = shortEdge * 0.5f
        val isCircularButton = abs(width - height) <= 6f * safeDensity && shortEdge <= 84f * safeDensity
        if (isCircularButton) return capsule
        val dp = if (radiusDp > 0) radiusDp.toFloat() else UNIFIED_SYSTEM_UI_RADIUS_DP
        return min(dp * safeDensity, capsule)
    }

    const val IOS27_LEFT_EDGE_DOT = 0.08f
    const val IOS27_RIGHT_EDGE_DOT = 0.92f

    fun snapIos27TintLevel(value: Float): Float = when {
        value < 0.25f -> 0f
        value < 0.75f -> 0.5f
        else -> 1f
    }

    /** During drag, magnetically snaps only around the center detent (0.5) while staying continuous elsewhere. */
    fun magneticDragIos27TintLevel(value: Float, centerSnapRadius: Float = 0.035f): Float {
        val clamped = value.coerceIn(0f, 1f)
        return if (abs(clamped - 0.5f) <= centerSnapRadius) 0.5f else clamped
    }

    /**
     * On finger release, snaps all the way to 0.0 or 1.0 when released past the left/right dots,
     * snaps to 0.5 near the center dot, and keeps any other continuous value as-is.
     */
    fun releaseSnapIos27TintLevel(value: Float, centerSnapRadius: Float = 0.035f): Float {
        val clamped = value.coerceIn(0f, 1f)
        return when {
            clamped <= IOS27_LEFT_EDGE_DOT -> 0f
            clamped >= IOS27_RIGHT_EDGE_DOT -> 1f
            abs(clamped - 0.5f) <= centerSnapRadius -> 0.5f
            else -> clamped
        }
    }
    fun linkedBlurRadius(level: Float): Int {
        val start = 0.70f
        val t = ((level - start) / (IOS27_RIGHT_EDGE_DOT - start)).coerceIn(0f, 1f)
        return lerp(4f, 20f, t * t * (3f - 2f * t)).roundToInt()
    }

    fun ios27TintProfile(
        tintLevel: Float,
        night: Boolean,
        role: LiquidGlassSurfaceRole = LiquidGlassSurfaceRole.PANEL,
    ): Ios27TintTierProfile {
        val t = tintLevel.coerceIn(0f, 1f)
        fun triLerp(v0: Float, vMid: Float, v1: Float): Float = if (t <= 0.5f) {
            lerp(v0, vMid, t * 2f)
        } else {
            lerp(vMid, v1, (t - 0.5f) * 2f)
        }
        val isPanel = role == LiquidGlassSurfaceRole.PANEL
        val lightButton = !night && role == LiquidGlassSurfaceRole.BUTTON
        // Keep the glass neutral so the backdrop supplies its hue. Light controls need
        // additional contrast on dark wallpaper to keep dark labels legible.
        val veilAlpha = when {
            lightButton -> triLerp(0.14f, 0.32f, 0.58f)
            night && isPanel -> triLerp(0.04f, 0.14f, 0.38f)
            night -> triLerp(0.07f, 0.19f, 0.44f)
            isPanel -> triLerp(0.06f, 0.20f, 0.48f)
            else -> triLerp(0.09f, 0.26f, 0.52f)
        }
        // Changing RGB and alpha together can reverse a drag step after 8-bit rounding.
        val neutral = when {
            lightButton -> 1f
            night -> triLerp(0.18f, 0.13f, 0.09f)
            else -> triLerp(1f, 0.985f, 0.96f)
        }
        return Ios27TintTierProfile(
            veilR = neutral,
            veilG = neutral,
            veilB = neutral,
            veilAlpha = veilAlpha,
            blackVeilAlpha = if (lightButton) triLerp(0.38f, 0.48f, 0.63f) else null,
        )
    }

    /** iOS 27 lens geometry with neutral glass tints for SystemUI. */
    fun ios27Spec(
        role: LiquidGlassSurfaceRole,
        night: Boolean,
        tone: Float = 0f,
        tintEnabled: Boolean = true,
        opacityScale: Float = 1f,
    ): Ios27GlassSpec {
        val base = when (role) {
            LiquidGlassSurfaceRole.PANEL -> if (night) {
                Ios27GlassSpec(
                    tintR = 0.13f, tintG = 0.13f, tintB = 0.13f, tintAlpha = 0.18f,
                    contrast = -0.18f,
                    refractionDp = 60f, bevelDp = 20f,
                    brightness = 1.0f,
                    rim = 0f, rimWidthDp = 1.3f, rimTail = 0f, rimFocus = 0f, rimAdded = 0f,
                    menuRimSide = 0.75f, menuRimCorner = 0.10f, menuRimFlat = 0.03f, menuRimShine = 0.22f,
                    hairline = 0f, hairlineSide = 0f,
                )
            } else {
                Ios27GlassSpec(
                    tintR = 0.985f, tintG = 0.985f, tintB = 0.985f, tintAlpha = 0.18f,
                    contrast = 0.14f,
                    refractionDp = 60f, bevelDp = 20f,
                    brightness = 1.03f,
                    rim = 0f, rimWidthDp = 1.3f, rimTail = 0f, rimFocus = 0f, rimAdded = 0f,
                    menuRimSide = 0.35f, menuRimCorner = 0.22f, menuRimFlat = 0.12f, menuRimShine = 0.16f,
                    hairline = 0f, hairlineSide = 0f,
                )
            }
            LiquidGlassSurfaceRole.BUTTON -> if (night) {
                Ios27GlassSpec(
                    tintR = 0.13f, tintG = 0.13f, tintB = 0.13f, tintAlpha = 0.26f,
                    contrast = -0.4f,
                    refractionDp = 60f, bevelDp = 20f,
                    brightness = 1.0f,
                    rim = 0.28f, rimWidthDp = 1.2f, rimTail = 0.17f, rimFocus = 1.0f, rimAdded = 0.38f,
                    menuRimSide = 0f, menuRimCorner = 0f, menuRimFlat = 0f, menuRimShine = 0f,
                    hairline = 0f, hairlineSide = 0.75f,
                )
            } else {
                Ios27GlassSpec(
                    tintR = 0.985f, tintG = 0.985f, tintB = 0.985f, tintAlpha = 0.30f,
                    contrast = 0.4f,
                    refractionDp = 60f, bevelDp = 20f,
                    brightness = 1.0f,
                    rim = 0.28f, rimWidthDp = 1.2f, rimTail = 0.17f, rimFocus = 1.0f, rimAdded = 0.38f,
                    menuRimSide = 0f, menuRimCorner = 0f, menuRimFlat = 0f, menuRimShine = 0f,
                    hairline = 0.25f, hairlineSide = 0.75f,
                )
            }
            LiquidGlassSurfaceRole.SLIDER_TRACK -> if (night) {
                Ios27GlassSpec(
                    tintR = 0.13f, tintG = 0.13f, tintB = 0.13f, tintAlpha = 0.24f,
                    contrast = -0.4f,
                    refractionDp = 60f, bevelDp = 20f,
                    brightness = 1.0f,
                    rim = 0.35f, rimWidthDp = 1.3f, rimTail = 0f, rimFocus = 0f, rimAdded = 0f,
                    menuRimSide = 0f, menuRimCorner = 0f, menuRimFlat = 0f, menuRimShine = 0f,
                    hairline = 0f, hairlineSide = 0.55f,
                )
            } else {
                Ios27GlassSpec(
                    tintR = 0.985f, tintG = 0.985f, tintB = 0.985f, tintAlpha = 0.28f,
                    contrast = 0.4f,
                    refractionDp = 60f, bevelDp = 20f,
                    brightness = 1.0f,
                    rim = 0.60f, rimWidthDp = 1.3f, rimTail = 0f, rimFocus = 0f, rimAdded = 0f,
                    menuRimSide = 0f, menuRimCorner = 0f, menuRimFlat = 0f, menuRimShine = 0f,
                    hairline = 0.35f, hairlineSide = 0.55f,
                )
            }
            LiquidGlassSurfaceRole.SLIDER_PROGRESS -> if (night) {
                Ios27GlassSpec(
                    tintR = 0.98f, tintG = 0.98f, tintB = 0.98f, tintAlpha = 0.84f,
                    contrast = 0f,
                    refractionDp = 24f, bevelDp = 10f,
                    brightness = 1.05f,
                    rim = 0.26f, rimWidthDp = 1.2f, rimTail = 0.10f, rimFocus = 0.5f, rimAdded = 0.30f,
                    menuRimSide = 0f, menuRimCorner = 0f, menuRimFlat = 0f, menuRimShine = 0f,
                    hairline = 0.12f, hairlineSide = 0.20f,
                )
            } else {
                Ios27GlassSpec(
                    tintR = 1.0f, tintG = 1.0f, tintB = 1.0f, tintAlpha = 0.86f,
                    contrast = 0f,
                    refractionDp = 24f, bevelDp = 10f,
                    brightness = 1.05f,
                    rim = 0.26f, rimWidthDp = 1.2f, rimTail = 0.10f, rimFocus = 0.5f, rimAdded = 0.30f,
                    menuRimSide = 0f, menuRimCorner = 0f, menuRimFlat = 0f, menuRimShine = 0f,
                    hairline = 0.12f, hairlineSide = 0.20f,
                )
            }
        }
        val scale = opacityScale.coerceIn(0f, 2f)
        if (!tintEnabled && role != LiquidGlassSurfaceRole.SLIDER_PROGRESS) {
            return base.copy(tintAlpha = 0f, contrast = 0f, brightness = 1.0f)
        }
        val t = tone.coerceIn(-1f, 1f)
        if (role == LiquidGlassSurfaceRole.SLIDER_PROGRESS) return base
        val toned = if (abs(t) <= 0.001f) {
            base
        } else if (role == LiquidGlassSurfaceRole.PANEL) {
            if (t > 0f) {
                if (night) {
                    base.copy(
                        tintR = lerp(base.tintR, 0.94f, t),
                        tintG = lerp(base.tintG, 0.94f, t),
                        tintB = lerp(base.tintB, 0.94f, t),
                        tintAlpha = (base.tintAlpha + 0.18f * t).coerceIn(0f, 0.85f),
                        contrast = base.contrast * (1f - t),
                    )
                } else {
                    base.copy(
                        tintR = 1.0f,
                        tintG = 1.0f,
                        tintB = 1.0f,
                        tintAlpha = (base.tintAlpha + 0.26f * t).coerceIn(0f, 0.85f),
                    )
                }
            } else {
                val k = -t
                if (night) {
                    base.copy(
                        tintR = lerp(base.tintR, 0.02f, k),
                        tintG = lerp(base.tintG, 0.02f, k),
                        tintB = lerp(base.tintB, 0.02f, k),
                        tintAlpha = (base.tintAlpha + 0.28f * k).coerceIn(0f, 0.85f),
                    )
                } else {
                    base.copy(
                        tintR = lerp(base.tintR, 0.08f, k),
                        tintG = lerp(base.tintG, 0.08f, k),
                        tintB = lerp(base.tintB, 0.08f, k),
                        tintAlpha = (base.tintAlpha + 0.26f * k).coerceIn(0f, 0.85f),
                        contrast = base.contrast * (1f - k),
                    )
                }
            }
        } else {
            val weight = if (role == LiquidGlassSurfaceRole.SLIDER_TRACK || role == LiquidGlassSurfaceRole.BUTTON) 0.45f else 1f
            val delta = t * weight
            if (delta > 0f) {
                base.copy(
                    tintR = lerp(base.tintR, 0.98f, delta * 0.85f),
                    tintG = lerp(base.tintG, 0.98f, delta * 0.85f),
                    tintB = lerp(base.tintB, 0.98f, delta * 0.85f),
                    tintAlpha = (base.tintAlpha + 0.14f * delta).coerceIn(0f, 0.95f),
                    contrast = if (base.contrast < 0f) base.contrast * (1f - delta) else base.contrast,
                )
            } else {
                val k = -delta
                base.copy(
                    tintR = lerp(base.tintR, 0.05f, k * 0.85f),
                    tintG = lerp(base.tintG, 0.05f, k * 0.85f),
                    tintB = lerp(base.tintB, 0.05f, k * 0.85f),
                    tintAlpha = (base.tintAlpha + 0.18f * k).coerceIn(0f, 0.95f),
                    contrast = if (base.contrast > 0f) base.contrast * (1f - k) else base.contrast,
                )
            }
        }
        if (abs(scale - 1f) <= 0.001f) return toned
        val maxAlpha = if (role == LiquidGlassSurfaceRole.PANEL) 0.85f else 0.95f
        return toned.copy(
            tintAlpha = (toned.tintAlpha * scale).coerceIn(0f, maxAlpha),
            contrast = if (scale < 1f) toned.contrast * scale else toned.contrast,
        )
    }

    fun chromaticAberration(role: LiquidGlassSurfaceRole, dispersion: Float = PanelSettings.DEFAULT_DISPERSION): Float {
        val amount = dispersion.coerceIn(0f, 1f)
        val scale = when (role) {
            LiquidGlassSurfaceRole.PANEL -> 1.0f
            LiquidGlassSurfaceRole.BUTTON -> 1.0f
            LiquidGlassSurfaceRole.SLIDER_TRACK -> 0.88f
            LiquidGlassSurfaceRole.SLIDER_PROGRESS -> 0.48f
        }
        return amount * scale
    }

    fun effectiveDispersion(
        role: LiquidGlassSurfaceRole,
        dispersion: Float = PanelSettings.DEFAULT_DISPERSION,
        dispersionScale: Float = 0f,
    ): Float {
        val amount = dispersionScale.coerceIn(0f, 1.5f)
        val roleScale = chromaticAberration(role, 1f)
        return (amount * roleScale).coerceIn(0f, 1.5f)
    }

    /** Eight angular rim stops from top (0) to right side (PI/2), matching GlassRenderer.menuRimTurns. */
    fun menuRimTurns(width: Float, height: Float, radius: Float): FloatArray {
        val halfWidth = (width * 0.5f).coerceAtLeast(0.001f)
        val halfHeight = (height * 0.5f).coerceAtLeast(0.001f)
        val round = radius.coerceIn(0f, min(halfWidth, halfHeight))
        val along = floatArrayOf(1.53f, 1f, 0.3f, 0f, 0f, 0f)
        val down = floatArrayOf(0f, 0f, 0.3f, 1f, 1.5f, 2f)
        val stops = FloatArray(8)
        stops[0] = 0f
        for (i in 0 until 6) {
            val x = (halfWidth - min(along[i] * round, halfWidth)).coerceAtLeast(0f)
            val y = (halfHeight - min(down[i] * round, halfHeight)).coerceAtLeast(0f)
            stops[i + 1] = maxOf(stops[i], atan2(x, y))
        }
        stops[7] = (PI * 0.5).toFloat()
        return stops
    }

    /**
     * Extent and exponent of a corner that eases into the straight edge, like iOS continuous corners.
     * The curve starts up to 1.528 radii from the corner and crosses the diagonal exactly where the
     * circular arc does. Returns zeros (plain arc) when there is no room, as with capsules and circles.
     */
    fun continuousCorner(width: Float, height: Float, radius: Float): FloatArray {
        val extent = min(radius * 1.528f, min(width, height) * 0.5f)
        if (radius <= 0.5f || extent <= radius * 1.02f) return floatArrayOf(0f, 0f)
        val diagonal = (1f - sqrt(0.5f)) * radius / extent
        return floatArrayOf(extent, -1f / log2(1f - diagonal))
    }

    fun refractionHeightPx(
        width: Float,
        height: Float,
        density: Float,
        role: LiquidGlassSurfaceRole = LiquidGlassSurfaceRole.PANEL,
        style: LiquidGlassStyle = LiquidGlassStyle.IOS27,
    ): Float {
        val scale = density.coerceAtLeast(1f)
        val halfMinor = min(width, height).coerceAtLeast(1f) * 0.5f
        return min(ios27Spec(role, night = false).bevelDp * scale, halfMinor * 0.5f).coerceAtLeast(1f)
    }

    fun refractionAmountPx(
        amount: Float,
        density: Float,
        role: LiquidGlassSurfaceRole = LiquidGlassSurfaceRole.PANEL,
        style: LiquidGlassStyle = LiquidGlassStyle.IOS27,
    ): Float = ios27Spec(role, night = false).refractionDp * density.coerceAtLeast(1f) * amount.coerceIn(0f, 1f)

    fun tintRgba(
        night: Boolean,
        tone: Float,
        role: LiquidGlassSurfaceRole = LiquidGlassSurfaceRole.PANEL,
        style: LiquidGlassStyle = LiquidGlassStyle.IOS27,
        tintEnabled: Boolean = true,
        opacityScale: Float = 1f,
    ): FloatArray {
        val scale = opacityScale.coerceIn(0f, 2f)
        if ((!tintEnabled || scale <= 0.001f) && role != LiquidGlassSurfaceRole.SLIDER_PROGRESS) {
            return floatArrayOf(0f, 0f, 0f, 0f)
        }
        val spec = ios27Spec(role, night, tone, tintEnabled, scale)
        return floatArrayOf(spec.tintR, spec.tintG, spec.tintB, spec.tintAlpha)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}

internal const val LiquidGlassIos27Shader = """
    uniform shader content;
    uniform float2 uSize;
    uniform float uRadius;
    uniform float uDensity;
    uniform float uRefractionPx;
    uniform float uBevelPx;
    uniform float uSaturation;
    uniform float uBrightness;
    uniform float uColorContrast;
    uniform float4 uTint;
    uniform float uContrast;
    uniform float uBlackVeilAlpha;
    uniform float4 uRim;
    uniform float uRimAdded;
    uniform float2 uHairline;
    uniform float4 uMenuRim;
    uniform float4 uShineTurns0;
    uniform float4 uShineTurns1;
    uniform float4 uShineLit0;
    uniform float4 uShineLit1;
    uniform float uHighlight;
    uniform float uAmount;
    uniform float uDispersion;
    uniform float4 uRimColor;
    uniform float2 uCorner;
    uniform float2 uTouch;
    uniform float2 uGlow;

    float sdRoundedRect(float2 centered, float2 halfSize, float radius) {
        float2 q = abs(centered) - (halfSize - float2(radius));
        return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - radius;
    }

    float2 roundedBoxNormal(float2 centered, float2 halfSize, float radius) {
        float2 q = abs(centered) - (halfSize - float2(radius));
        float2 outward;
        if (q.x > 0.0 && q.y > 0.0) {
            outward = normalize(max(q, float2(0.0001)));
        } else {
            outward = q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0);
        }
        float2 signs = float2(centered.x >= 0.0 ? 1.0 : -1.0, centered.y >= 0.0 ? 1.0 : -1.0);
        return outward * signs;
    }

    // Superellipse corner. Returns the distance in x and the outward normal in yz.
    float3 continuousEdge(float2 centered, float2 halfSize) {
        float2 q = abs(centered) - (halfSize - float2(uCorner.x));
        float2 signs = float2(centered.x >= 0.0 ? 1.0 : -1.0, centered.y >= 0.0 ? 1.0 : -1.0);
        if (q.x <= 0.0 || q.y <= 0.0) {
            float2 side = q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0);
            return float3(max(q.x, q.y) - uCorner.x, side * signs);
        }
        float2 u = q / uCorner.x;
        float major = max(max(u.x, u.y), 0.0001);
        float2 slope = pow(u / major, float2(uCorner.y - 1.0));
        float sum = dot(slope, u / major);
        float norm = major * pow(sum, 1.0 / uCorner.y);
        float steep = length(slope) * pow(sum, 1.0 / uCorner.y - 1.0);
        return float3((norm - 1.0) * uCorner.x / max(steep, 0.0001), normalize(slope) * signs);
    }

    half4 sampleClamped(float2 p) {
        float2 lo = float2(min(1.5, uSize.x * 0.25), min(1.5, uSize.y * 0.25));
        float2 hi = max(uSize - lo, lo);
        return content.eval(clamp(p, lo, hi));
    }

    float shineOverlap(float a, float b, float begin, float end) {
        return max(min(b, end) - max(a, begin), 0.0);
    }

    float shineAcross(float inset) {
        float dp = inset / max(uDensity, 0.001);
        float halfPixel = 0.5 / max(uDensity, 0.001);
        float a = max(dp - halfPixel, 0.0);
        float b = dp + halfPixel;
        float sum =
            shineOverlap(a, b, 0.0, 0.333333333) +
            0.70 * shineOverlap(a, b, 0.333333333, 0.666666667) +
            0.47 * shineOverlap(a, b, 0.666666667, 1.0) +
            0.18 * shineOverlap(a, b, 1.0, 1.666666667) +
            0.12 * shineOverlap(a, b, 1.666666667, 2.333333333) +
            0.085 * shineOverlap(a, b, 2.333333333, 3.0) +
            0.065 * shineOverlap(a, b, 3.0, 3.666666667) +
            0.045 * shineOverlap(a, b, 3.666666667, 4.333333333) +
            0.035 * shineOverlap(a, b, 4.333333333, 5.0);
        return sum / max(b - a, 0.0001);
    }

    float shineAround(float turn) {
        float4 next0 = float4(uShineTurns0.yzw, uShineTurns1.x);
        float3 next1 = uShineTurns1.yzw;
        float4 rise0 = float4(uShineLit0.yzw, uShineLit1.x) - uShineLit0;
        float3 rise1 = uShineLit1.yzw - uShineLit1.xyz;
        float4 progress0 = clamp(
            (turn - uShineTurns0) / max(next0 - uShineTurns0, float4(0.00001)),
            float4(0.0), float4(1.0)
        );
        float3 progress1 = clamp(
            (float3(turn) - uShineTurns1.xyz) / max(next1 - uShineTurns1.xyz, float3(0.00001)),
            float4(0.0).xyz, float4(1.0).xyz
        );
        return max(uShineLit0.x + dot(rise0, progress0) + dot(rise1, progress1), 0.0);
    }

    float menuLineStrength(float x, float2 halfSize, float radius) {
        float halfW = max(halfSize.x, 0.001);
        float shortest = min(halfSize.x, halfSize.y);
        float r = min(radius, shortest);
        float across = min(r / (2.0 * halfW), 0.4);
        float fraction = clamp(x / (halfW * 2.0), 0.0, 1.0);
        float fromSide = min(fraction, 1.0 - fraction);
        float firstStop = max(across * 0.25, 0.0001);
        float between = mix(uMenuRim.x, uMenuRim.y, clamp(fromSide / firstStop, 0.0, 1.0));
        return mix(
            between, uMenuRim.z,
            clamp((fromSide - firstStop) / max(across - firstStop, 0.0001), 0.0, 1.0)
        );
    }

    half4 main(float2 coord) {
        float2 halfSize = max(uSize * 0.5, float2(1.0));
        float2 centered = coord - halfSize;
        float radius = min(uRadius, min(halfSize.x, halfSize.y));
        float sd;
        float2 normal;
        if (uCorner.x > 0.0) {
            float3 edge = continuousEdge(centered, halfSize);
            sd = edge.x;
            normal = edge.yz;
        } else {
            sd = sdRoundedRect(centered, halfSize, radius);
            normal = roundedBoxNormal(centered, halfSize, radius);
        }
        if (sd > 1.0) {
            return half4(0.0);
        }
        float shape = smoothstep(0.6, -1.0, sd);
        float inset = max(-sd, 0.0);

        float halfMinor = max(min(halfSize.x, halfSize.y), 1.0);
        float bevel = max(min(uBevelPx, halfMinor * 0.5), 1.0);
        float rise = 1.0 - clamp(inset / bevel, 0.0, 1.0);
        float depth = min(uRefractionPx * uAmount, halfMinor) * (1.0 - sqrt(max(1.0 - rise * rise, 0.0)));
        float2 shift = -normal * depth;
        half4 base = sampleClamped(coord + shift);
        if (uDispersion > 0.001 && depth > 0.01) {
            // Edge-only chromatic split: red/blue refract slightly more/less than green.
            float k = uDispersion * 0.6;
            base.r = sampleClamped(coord + shift * (1.0 + k)).r;
            base.b = sampleClamped(coord + shift * (1.0 - k)).b;
        }

        float alpha = float(base.a);
        if (alpha <= 0.0001) {
            return half4(0.0);
        }
        float3 color = float3(base.rgb) / alpha;
        const float3 luma = float3(0.2126, 0.7152, 0.0722);
        float veil = uTint.a;
        float darkField = 0.0;
        if (uBlackVeilAlpha > 0.0 || abs(uContrast) > 0.0001) {
            float2 spread = halfSize * 0.6;
            half4 behind = sampleClamped(halfSize);
            behind += sampleClamped(halfSize + spread * float2(-0.3, -0.2));
            behind += sampleClamped(halfSize + spread * float2( 0.3, -0.2));
            behind += sampleClamped(halfSize + spread * float2(-0.3,  0.2));
            behind += sampleClamped(halfSize + spread * float2( 0.3,  0.2));
            behind *= 0.2;
            float behindAlpha = float(behind.a);
            if (behindAlpha > 0.001) {
                float behindLuma = dot(float3(behind.rgb) / behindAlpha, luma);
                float confidence = smoothstep(0.0, 0.25, behindAlpha);
                if (uBlackVeilAlpha > 0.0) {
                    darkField = (1.0 - smoothstep(0.0, 0.65, behindLuma)) * confidence;
                    veil = mix(veil, uBlackVeilAlpha, darkField);
                } else {
                    float clash = clamp((sign(uContrast) * (dot(uTint.rgb, luma) - behindLuma) - 0.3) / 0.5, 0.0, 1.0);
                    veil += (1.0 - veil) * clash * confidence * abs(uContrast);
                }
            }
        }

        float gray = dot(color, luma);
        float effBright = mix(1.0, uBrightness, uAmount);
        float effContrast = mix(1.0, uColorContrast, uAmount);
        color = mix(float3(gray), color, uSaturation) * effBright;
        color = clamp((color - 0.5) * effContrast + 0.5, 0.0, 1.0);
        float cover = clamp(veil * uAmount, 0.0, 1.0);
        float3 rgb = mix(color, uTint.rgb, cover);

        if (uHighlight > 0.5) {
            float px = max(uDensity, 1.0);
            float darkRim = darkField * (1.0 - clamp(uRimColor.a, 0.0, 1.0));
            float tintLuma = dot(uTint.rgb, luma);
            float3 highlightTint = mix(float3(1.0), mix(float3(1.0), uTint.rgb, 0.55), cover);
            highlightTint = mix(highlightTint, uRimColor.rgb, clamp(uRimColor.a, 0.0, 1.0));
            float highlightAtten = mix(1.0, mix(0.45, 1.0, tintLuma), cover * (1.0 - clamp(uRimColor.a, 0.0, 1.0)));
            if (uRim.x > 0.0001) {
                float rise2 = normal.y * normal.y;
                float rise4 = rise2 * rise2;
                float rise16 = rise4 * rise4 * rise4 * rise4;
                float facing = mix(rise2, 0.5 * rise2 * abs(normal.y) * (1.0 + rise16), uRim.w);
                float inner = max(inset - mix(0.67, 0.46, darkRim) * px, 0.0);
                float band = clamp(1.0 - inner / max(uRim.y * px, 0.001), 0.0, 1.0);
                band = mix(band, band * band, darkRim * 0.65);
                float tail = clamp(1.0 - inner / max(4.5 * px, 0.001), 0.0, 1.0);
                // The straight highlight stays about 48/255 above black-backed glass
                // at all three stops. Keep the lens and rim width independent of tint.
                float shine = min(uRim.x * uAmount * facing * mix(band, tail, uRim.z), 1.0);
                float3 reflection = max(highlightTint - (1.0 - uRimAdded) * rgb, float3(0.0)) * highlightAtten;
                rgb += mix(reflection, float3(0.68), darkRim) * shine;
            }

            float line = clamp((0.67 * px - inset) + 0.5, 0.0, 1.0) * uAmount * (1.0 - darkRim);
            float darken = mix(uHairline.x, uHairline.y, pow(abs(normal.x), 3.0));
            darken = max(darken, menuLineStrength(coord.x, halfSize, radius));
            if ((uHairline.x > 0.0 || uHairline.y > 0.0 ||
                 max(uMenuRim.x, max(uMenuRim.y, uMenuRim.z)) > 0.0) && line > 0.0) {
                half4 behindSample = sampleClamped(coord - normal * max(1.5 * px, 1.5));
                float behindAlpha = float(behindSample.a);
                float3 under = behindAlpha > 0.0001 ? mix(float3(behindSample.rgb) / behindAlpha, uTint.rgb, cover) : rgb;
                float3 reduced = max(under - float3(0.298), 0.22 * under);
                rgb = mix(rgb, mix(under, reduced, clamp(darken, 0.0, 1.0)), line);
            }

            float rimReach = mix(1.0, 2.2, clamp(uRimColor.a, 0.0, 1.0));
            if (uMenuRim.w > 0.0 && inset < 5.0 * rimReach * px + 1.0) {
                float turn = atan(abs(centered.x), abs(centered.y));
                rgb += highlightTint * (shineAround(turn) * shineAcross(inset / rimReach) * uAmount * highlightAtten);
            }
            if (uRimColor.a > 0.01 && inset < 22.0 * px) {
                float tbMask = normal.y * normal.y;
                float inward = pow(1.0 - clamp(inset / (22.0 * px), 0.0, 1.0), 2.3) * tbMask;
                rgb += uRimColor.rgb * (inward * 0.24 * uAmount * clamp(uRimColor.a, 0.0, 1.0));
            }
        }

        if (uGlow.y > 0.0) {
            float reach = length(coord - uTouch) / max(uGlow.x, 1.0);
            float grain = (fract(52.9829189 * fract(dot(coord, float2(0.06711056, 0.00583715)))) - 0.5) / 255.0;
            rgb += float3(max(exp(-1.6 * reach * reach * reach) * uGlow.y + grain, 0.0));
        }

        rgb = clamp(rgb, float3(0.0), float3(1.0));
        float outAlpha = clamp(alpha * shape, 0.0, 1.0);
        return half4(half3(rgb * outAlpha), half(outAlpha));
    }
"""

internal const val LiquidGlassPanelShader = LiquidGlassIos27Shader

/** Input name the ROM's own backdrop materials use (com.oplus.posteffect.agsl). */
internal const val PlatformBackdropInput = "uniBDFBitmap"

/**
 * The iOS 27 glass for ColorOS backdrop nodes. The ROM passes one downscaled image of the whole
 * window instead of the area behind the node, and its materials place it with uMatrix and
 * uMatrixParams. Until those are filled in the image has no position, so only the tint is drawn.
 */
internal val LiquidGlassPlatformBackdropShader: String = LiquidGlassIos27Shader
    .replaceOnce(
        "uniform shader content;",
        "uniform shader $PlatformBackdropInput;\n    uniform float3x3 uMatrix;\n    uniform float4 uMatrixParams;",
    )
    .replaceOnce(
        "return content.eval(clamp(p, lo, hi));",
        """float2 scale = max(uMatrixParams.xy, float2(0.0000001));
        float2 mapped = (uMatrix * float3((clamp(p, lo, hi) - uMatrixParams.zw) / scale / scale, 0.0)).xy;
        return half4($PlatformBackdropInput.eval(mapped).rgb, 1.0);""",
    )
    .replaceOnce(
        "float halfMinor = max(min(halfSize.x, halfSize.y), 1.0);",
        """if (uMatrix[0][0] == 1.0 && uMatrix[1][1] == 1.0 &&
            uMatrixParams.x == 1.0 && uMatrixParams.y == 1.0 && uMatrixParams.z == 0.0 && uMatrixParams.w == 0.0) {
            float flatAlpha = shape * max(uTint.a, 0.12);
            return half4(half3(uTint.rgb * flatAlpha), half(flatAlpha));
        }

        float halfMinor = max(min(halfSize.x, halfSize.y), 1.0);""",
    )

private fun String.replaceOnce(old: String, new: String): String {
    val at = indexOf(old)
    check(at >= 0 && indexOf(old, at + 1) < 0) { "Glass shader changed: $old" }
    return substring(0, at) + new + substring(at + old.length)
}
