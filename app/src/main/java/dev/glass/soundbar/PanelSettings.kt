package dev.glass.soundbar

import android.content.Context
import android.content.res.Configuration
import android.util.Log
import com.mi.onextbox.lsp.compat.HookConfigSnapshot
import com.mi.onextbox.lsp.compat.SafeModeRuntime

internal enum class MaterialStyle(val key: String, val title: String) {
    COLOR_OS_17("coloros17", "ColorOS 17"),
    IOS_27("ios27", "iOS 27");

    companion object {
        fun fromKey(key: String?): MaterialStyle =
            entries.firstOrNull { it.key == key } ?: IOS_27
    }
}

internal enum class LiquidGlassStyle(val key: String, val title: String) {
    IOS27("ios27", "iOS 27");

    companion object {
        fun fromKey(key: String?): LiquidGlassStyle =
            entries.firstOrNull { it.key == key } ?: IOS27
    }
}

internal enum class GlassBlurFps(val fps: Int, val postEffectFrequency: Int) {
    STATIC(0, -1),
    FPS_30(30, 4),
    FPS_60(60, 2),
    FPS_120(120, 1);

    companion object {
        fun fromFps(fps: Int): GlassBlurFps =
            entries.firstOrNull { it.fps == fps } ?: FPS_60
    }
}

internal data class ScopedGlassConfig(
    val tintLevel: Float,
    val ios27Preset: String,
    val ios27CustomParams: String,
) {
    companion object {
        fun encodeMap(map: Map<String, ScopedGlassConfig>): String {
            if (map.isEmpty()) return ""
            return map.entries.joinToString("\n") { (key, cfg) ->
                listOf(
                    key,
                    cfg.tintLevel.coerceIn(0f, 1f).toString(),
                    cfg.ios27Preset,
                    cfg.ios27CustomParams,
                ).joinToString("\t")
            }
        }

        fun decodeMap(raw: String?): Map<String, ScopedGlassConfig> {
            if (raw.isNullOrBlank()) return emptyMap()
            val out = LinkedHashMap<String, ScopedGlassConfig>()
            for (line in raw.split('\n')) {
                if (line.isBlank()) continue
                val parts = line.split('\t')
                if (parts.size < 4) continue
                val key = parts[0].trim()
                if (key.isEmpty()) continue
                val tint = parts[1].toFloatOrNull()?.coerceIn(0f, 1f) ?: PanelSettings.DEFAULT_TINT_OPACITY
                // Support legacy 6-field entries (key, tint, p26, c26, p27, c27).
                val (preset27, custom27) = if (parts.size >= 6) {
                    parts[4] to parts[5]
                } else {
                    parts[2] to parts[3]
                }
                out[key] = ScopedGlassConfig(
                    tintLevel = tint,
                    ios27Preset = GlassOpticalPreset.normalizeKey(preset27),
                    ios27CustomParams = custom27,
                )
            }
            return out
        }
    }
}

internal data class PanelSettings(
    val enabled: Boolean = true,
    val size: Float = 1f,
    val tint: Float = 0.22f,
    val tone: Float = 0f,
    val ringerButton: Boolean = true,
    val dndButton: Boolean = true,
    val headsetButton: Boolean = true,
    val hideLabels: Boolean = false,
    val showCollapsedVolumePercentage: Boolean = false,
    val showExpandedVolumePercentage: Boolean = false,
    val volumePercentageOpacity: Float = DEFAULT_VOLUME_PERCENTAGE_OPACITY,
    val showControlCenterVolumePercentage: Boolean = false,
    val showControlCenterBrightnessPercentage: Boolean = false,
    val controlCenterPercentageOpacity: Float = DEFAULT_VOLUME_PERCENTAGE_OPACITY,
    val volumePercentageColor: Int? = null,
    val controlCenterPercentageColor: Int? = null,
    val controlCenterSliderOpacity: Float = DEFAULT_CONTROL_CENTER_SLIDER_OPACITY,
    val radiusScale: Float = 1f,
    val darkTone: Float = tone,
    val headsetModes: Int = 14,
    val autoThin: Boolean = true,
    val leftSide: Boolean = false,
    val blockAppVolume: Boolean = false,
    val portraitPosition: Float = 0f,
    val landscapePosition: Float = 0f,
    val hookLogLevel: Int = Log.INFO,
    val borderHighlight: Boolean = true,
    val lengthScale: Float = 1f,
    val mediaIconColor: Int? = null,
    val ringerIconColor: Int? = null,
    val alarmIconColor: Int? = null,
    val notificationIconColor: Int? = null,
    val hideMultiAppVolume: Boolean = false,
    val callIconColor: Int? = null,
    val liquidGlassMaterial: Boolean = false,
    val glassStyle: LiquidGlassStyle = LiquidGlassStyle.IOS27,
    val liquidGlassTint: Boolean = true,
    val nativePanelTint: Boolean = true,
    val nativeSliderTint: Boolean = true,
    val nativeSliderTone: Float = 0f,
    val nativeSliderDarkTone: Float = 0f,
    val liquidPanelTone: Float = 0f,
    val liquidPanelDarkTone: Float = 0f,
    val liquidSliderTint: Boolean = true,
    val liquidSliderTone: Float = 0f,
    val liquidSliderDarkTone: Float = 0f,
    val dispersion: Float = DEFAULT_DISPERSION,
    val nativePanelOpacity: Float = DEFAULT_TINT_OPACITY,
    val nativeSliderOpacity: Float = DEFAULT_TINT_OPACITY,
    val liquidPanelOpacity: Float = DEFAULT_TINT_OPACITY,
    val liquidSliderOpacity: Float = DEFAULT_TINT_OPACITY,
    val notificationLiquidGlass: Boolean = false,
    val headsUpLiquidGlass: Boolean = false,
    val fluidCloudLiquidGlass: Boolean = false,
    val fluidCloudTopGradient: Boolean = true,
    val controlCenterLiquidGlass: Boolean = false,
    val controlCenterTopButtonsGlass: Boolean = true,
    val controlCenterSlidersAndDevicesGlass: Boolean = true,
    val controlCenterSecondaryPagesGlass: Boolean = true,
    val hideControlCenterEditButton: Boolean = false,
    val hideControlCenterSettingsButton: Boolean = false,
    val lockscreenLiquidGlass: Boolean = false,
    val lockscreenClockLiquidGlass: Boolean = false,
    val launcherLiquidGlass: Boolean = false,
    val recentsLiquidGlass: Boolean = false,
    val shadeOverlayTone: Float = 0f,
    val shadeOverlayOpacity: Float = DEFAULT_TINT_OPACITY,
    val shadeBlurScale: Float = DEFAULT_TINT_OPACITY,
    val shadeGlassWhiteVeil: Boolean = true,
    // Older builds also used the glass tint slider for the full-screen backdrop.
    val shadeBackdropOpacity: Float = DEFAULT_TINT_OPACITY,
    val glassCornerRadiusDp: Int = 0, // Zero keeps each surface's default radius.
    val glassBlurFps: Int = 60,
    val ios27Preset: String = GlassOpticalPreset.DEFAULT.key,
    val ios27CustomParams: String = "",
    val ios27SavedPresets: String = "",
    val scopedGlassConfigs: String = "",
    val recentsBackdropTone: Float = 0f,
    val recentsBackdropOpacity: Float = DEFAULT_TINT_OPACITY,
    val recentsBackdropBlurScale: Float = DEFAULT_TINT_OPACITY,
    val glassContinuousCorners: Boolean = false,
    val glassTouchGlow: Boolean = false,
    val glassPressDeform: Boolean = false,
    /** Always on in this build. A stored or imported "off" is ignored, since no switch could turn it on again. */
    val mochiGlassEngine: Boolean = true,
    val mochiGlassStrength: Float = DEFAULT_MOCHI_STRENGTH,
    // Experiments on top of the mochi engine.
    val mochiAdaptive: Boolean = false,
    val mochiTiltLight: Boolean = false,
    val mochiMaterialize: Boolean = false,
    val mochiDarkTint: Float = DEFAULT_MOCHI_DARK_TINT,
    val glassLightSpread: Boolean = false,
    val sliderSparkles: Boolean = false,
    val planeFlight: Boolean = false,
) {
    fun hasFeatureOverride(feature: LiquidGlassFeature): Boolean =
        ScopedGlassConfig.decodeMap(scopedGlassConfigs).containsKey(feature.key)

    fun forFeature(feature: LiquidGlassFeature): PanelSettings {
        val cfg = ScopedGlassConfig.decodeMap(scopedGlassConfigs)[feature.key] ?: return this
        return copy(
            shadeOverlayOpacity = cfg.tintLevel.coerceIn(0f, 1f),
            ios27Preset = cfg.ios27Preset,
            ios27CustomParams = cfg.ios27CustomParams,
        )
    }

    fun withFeatureConfig(feature: LiquidGlassFeature, updated: PanelSettings): PanelSettings {
        val map = ScopedGlassConfig.decodeMap(scopedGlassConfigs).toMutableMap()
        map[feature.key] = ScopedGlassConfig(
            tintLevel = updated.shadeOverlayOpacity.coerceIn(0f, 1f),
            ios27Preset = GlassOpticalPreset.normalizeKey(updated.ios27Preset),
            ios27CustomParams = updated.ios27CustomParams,
        )
        return copy(
            ios27SavedPresets = updated.ios27SavedPresets,
            scopedGlassConfigs = ScopedGlassConfig.encodeMap(map),
        )
    }

    fun withoutFeatureConfig(feature: LiquidGlassFeature): PanelSettings {
        val map = ScopedGlassConfig.decodeMap(scopedGlassConfigs).toMutableMap()
        if (map.remove(feature.key) == null) return this
        return copy(scopedGlassConfigs = ScopedGlassConfig.encodeMap(map))
    }
    fun activeOpticalPresetKey(style: LiquidGlassStyle = LiquidGlassStyle.IOS27): String =
        GlassOpticalPreset.normalizeKey(ios27Preset)

    fun savedOpticalPresets(style: LiquidGlassStyle = LiquidGlassStyle.IOS27): List<SavedGlassPreset> =
        SavedGlassPreset.decodeList(ios27SavedPresets)

    fun opticalPreset(style: LiquidGlassStyle = LiquidGlassStyle.IOS27): GlassOpticalPreset =
        GlassOpticalPreset.fromKey(activeOpticalPresetKey(style))

    fun savedCustomOpticalParams(style: LiquidGlassStyle = LiquidGlassStyle.IOS27): GlassOpticalParams =
        GlassOpticalParams.decode(ios27CustomParams)

    fun effectiveOpticalParams(style: LiquidGlassStyle = LiquidGlassStyle.IOS27): GlassOpticalParams {
        return presetOpticalParams(style).resolveBlur(style, shadeOverlayOpacity)
            .copy(continuousCorners = glassContinuousCorners, mochiEngine = mochiGlassEngine, mochiStrength = if (mochiGlassEngine) mochiGlassStrength else 0f)
            .copy(
                mochiAdaptive = mochiGlassEngine && mochiAdaptive,
                mochiTiltLight = mochiGlassEngine && mochiTiltLight,
                mochiMaterialize = mochiGlassEngine && mochiMaterialize,
                mochiDarkTint = if (mochiGlassEngine) mochiDarkTint else 0f,
            )
    }

    private fun presetOpticalParams(style: LiquidGlassStyle): GlassOpticalParams {
        val key = activeOpticalPresetKey(style)
        if (key == GlassOpticalPreset.CUSTOM.key) {
            return savedCustomOpticalParams(style)
        }
        GlassOpticalPreset.savedId(key)?.let { savedId ->
            savedOpticalPresets(style).firstOrNull { it.id == savedId }?.let { return it.params }
        }
        return GlassOpticalParams.DEFAULT
    }

    // Ignore late slider callbacks while either parameter is controlled manually.
    fun withOuterTintLevel(level: Float): PanelSettings {
        if (presetOpticalParams(glassStyle).overridesOuterTintSlider) return this
        return copy(shadeOverlayOpacity = level.coerceIn(0f, 1f))
    }

    fun activeOpticalPresetLabel(
        style: LiquidGlassStyle = LiquidGlassStyle.IOS27,
        defaultLabel: String,
        customLabel: String,
    ): String {
        val key = activeOpticalPresetKey(style)
        if (key == GlassOpticalPreset.CUSTOM.key) return customLabel
        GlassOpticalPreset.savedId(key)?.let { savedId ->
            savedOpticalPresets(style).firstOrNull { it.id == savedId }?.let { return it.name }
        }
        return defaultLabel
    }

    fun withOpticalPresetKey(style: LiquidGlassStyle = LiquidGlassStyle.IOS27, key: String): PanelSettings =
        copy(ios27Preset = GlassOpticalPreset.normalizeKey(key))

    fun withOpticalPreset(style: LiquidGlassStyle = LiquidGlassStyle.IOS27, preset: GlassOpticalPreset): PanelSettings =
        withOpticalPresetKey(style, preset.key)

    fun withCustomOpticalParams(style: LiquidGlassStyle = LiquidGlassStyle.IOS27, params: GlassOpticalParams): PanelSettings =
        copy(ios27Preset = GlassOpticalPreset.CUSTOM.key, ios27CustomParams = params.clamped().encode())

    fun withSavedOpticalPreset(
        style: LiquidGlassStyle = LiquidGlassStyle.IOS27,
        name: String,
        params: GlassOpticalParams,
        id: String = System.currentTimeMillis().toString(36),
    ): PanelSettings {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return this
        val existing = savedOpticalPresets(style).toMutableList()
        val existingIdx = existing.indexOfFirst { it.name.equals(trimmed, ignoreCase = true) }
        val entry = if (existingIdx >= 0) {
            existing[existingIdx].copy(name = trimmed, params = params.clamped()).also { existing[existingIdx] = it }
        } else {
            SavedGlassPreset(id = id, name = trimmed, params = params.clamped()).also { existing.add(it) }
        }
        return copy(ios27SavedPresets = SavedGlassPreset.encodeList(existing), ios27Preset = entry.presetKey)
    }

    fun withoutSavedOpticalPreset(style: LiquidGlassStyle = LiquidGlassStyle.IOS27, id: String): PanelSettings {
        val filtered = savedOpticalPresets(style).filterNot { it.id == id }
        val encoded = SavedGlassPreset.encodeList(filtered)
        val wasActive = GlassOpticalPreset.savedId(activeOpticalPresetKey(style)) == id
        val nextKey = if (wasActive) GlassOpticalPreset.DEFAULT.key else activeOpticalPresetKey(style)
        return copy(ios27SavedPresets = encoded, ios27Preset = nextKey)
    }
    fun isNight(context: Context): Boolean =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** Whether the light effects may run. In ONextBox they have switches of their own, apart from the glass page's. */
    val lightAllowed: Boolean get() = true

    val lightsWanted: Boolean get() = lightAllowed && (glassLightSpread || sliderSparkles)

    fun panelTintEnabled(): Boolean = if (liquidGlassMaterial) liquidGlassTint else nativePanelTint

    fun sliderTintEnabled(): Boolean = if (liquidGlassMaterial) liquidSliderTint else nativeSliderTint

    fun panelTintOpacity(): Float = (if (liquidGlassMaterial) liquidPanelOpacity else nativePanelOpacity).coerceIn(0f, 1f)

    fun sliderTintOpacity(): Float = (if (liquidGlassMaterial) liquidSliderOpacity else nativeSliderOpacity).coerceIn(0f, 1f)

    fun glassOpacityScale(): Float = shadeOverlayOpacity.coerceIn(0f, 1f) * 2f

    fun panelTintAlphaScale(): Float = panelTintOpacity() * 2f

    fun sliderTintAlphaScale(): Float = sliderTintOpacity() * 2f

    fun panelToneFor(context: Context): Float {
        val night = isNight(context)
        return if (liquidGlassMaterial) {
            if (night) liquidPanelDarkTone else liquidPanelTone
        } else {
            if (night) darkTone else tone
        }
    }

    fun sliderToneFor(context: Context): Float {
        val night = isNight(context)
        return if (liquidGlassMaterial) {
            if (night) liquidSliderDarkTone else liquidSliderTone
        } else {
            if (night) nativeSliderDarkTone else nativeSliderTone
        }
    }

    fun materialStyle(): MaterialStyle =
        if (!liquidGlassMaterial) MaterialStyle.COLOR_OS_17 else MaterialStyle.IOS_27

    fun withMaterialStyle(style: MaterialStyle): PanelSettings = when (style) {
        MaterialStyle.COLOR_OS_17 -> copy(liquidGlassMaterial = false)
        MaterialStyle.IOS_27 -> copy(liquidGlassMaterial = true, glassStyle = LiquidGlassStyle.IOS27)
    }

    fun diagnosticSummary(): String {
        val enabledFeatures = buildList {
            if (liquidGlassMaterial) add("volume")
            if (notificationLiquidGlass) add("notification")
            if (headsUpLiquidGlass) add("heads_up")
            if (fluidCloudLiquidGlass) add("fluid_cloud")
            if (controlCenterLiquidGlass) add("control_center")
            if (lockscreenLiquidGlass) add("lockscreen")
            if (lockscreenClockLiquidGlass) add("lockscreen_clock")
            if (launcherLiquidGlass) add("launcher")
            if (recentsLiquidGlass) add("recents")
        }
        val overrides = ScopedGlassConfig.decodeMap(scopedGlassConfigs).keys.sorted()
        return "moduleEnabled=$enabled, features=${enabledFeatures.ifEmpty { listOf("none") }.joinToString(",")}, " +
            "blurFps=${glassBlurFps}Hz, radiusDp=$glassCornerRadiusDp, " +
            "overrides=${overrides.ifEmpty { listOf("none") }.joinToString(",")}"
    }

    fun toneFor(context: Context): Float = panelToneFor(context)

    fun positionFor(context: Context): Float =
        if (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            landscapePosition
        } else portraitPosition

    companion object {
        const val DEFAULT_DISPERSION = 0f
        const val DEFAULT_TINT_OPACITY = 0.5f
        const val DEFAULT_MOCHI_STRENGTH = 0.7f
        const val DEFAULT_MOCHI_DARK_TINT = 0.5f
        const val DEFAULT_VOLUME_PERCENTAGE_OPACITY = 1f
        const val DEFAULT_CONTROL_CENTER_SLIDER_OPACITY = 1f
        const val MAX_GLASS_RADIUS_DP = 48
        /** Every key is stored in the module's shared feature preferences under this prefix. */
        const val PREFIX = "colorglass_"
        /** The page's master switch, kept outside the prefix because the page already used it. */
        const val MASTER_KEY = "coui_soft_light_glass"
        const val LIGHT_SPREAD_KEY = PREFIX + "glass_light_spread"
        const val SPARKLES_KEY = PREFIX + "slider_sparkles"
        const val PLANE_KEY = PREFIX + "plane_flight"
        val LIGHT_KEYS = setOf(LIGHT_SPREAD_KEY, SPARKLES_KEY, PLANE_KEY)

        private class Snapshot(val identity: Any, val value: PanelSettings)
        @Volatile private var snapshot: Snapshot? = null

        /**
         * Hook side. The configuration map is replaced as a whole when a setting changes, so its
         * identity is the cache key and a draw never parses the values twice.
         */
        @Suppress("UNUSED_PARAMETER")
        fun read(context: Context? = null): PanelSettings {
            if (SafeModeRuntime.blocked) return DISABLED
            val identity = HookConfigSnapshot.identity ?: return snapshot?.value ?: DISABLED
            snapshot?.let { if (it.identity === identity) return it.value }
            val value = runCatching { fromPreferences(identity as Map<String, *>) }
                .onFailure { ModuleDebugLog.e("GlassSoundbar", "Panel settings are unreadable", it) }
                .getOrDefault(DISABLED)
                // An unrelated setting changed: keep the same object for callers that compare it.
                .let { next -> snapshot?.value?.takeIf { it == next } ?: next }
            snapshot = Snapshot(identity, value)
            return value
        }

        private val DISABLED = PanelSettings(enabled = false)

        /**
         * What a fresh install shows, in stored form: 리노's own setup of 2026-12-30. [PanelSettings]'s own default
         * arguments are only the neutral starting point of the engine.
         */
        private val DEFAULT_VALUES: Map<String, Any?> = PanelSettings().toValues() +
            listOf(
                "recents_liquid_glass",
                "liquid_glass_material",
                "mochi_adaptive",
                "launcher_liquid_glass",
                "lockscreen_liquid_glass",
                "heads_up_liquid_glass",
                "glass_touch_glow",
                "glass_press_deform",
                "mochi_tilt_light",
                "fluid_cloud_liquid_glass",
                "mochi_materialize",
                "notification_liquid_glass",
                "control_center_liquid_glass",
                "glass_continuous_corners",
            ).associateWith { true } + mapOf(
                "liquid_slider_tint" to false,
                "glass_blur_fps" to 120,
                "shade_overlay_opacity" to 0f,
                "shade_blur_scale" to 0f,
                "shade_backdrop_opacity" to 0.2f,
                "mochi_glass_strength" to 0.8f,
                "mochi_dark_tint" to 0.19f,
                "ios27_preset" to GlassOpticalPreset.CUSTOM.key,
                "ios27_custom_params" to "blurRadius=4,refract=1.0,bevel=1.6,disp=0.0,sat=1.0,tint=1.0,rim=1.0,rimW=1.0,db=1.0,gc=1.0,customBlur=0,customTint=0",
                "scoped_glass_configs" to listOf(
                    "heads_up\t0.5\tcustom\tblurRadius=4,refract=1.0,bevel=1.6,disp=0.0,sat=1.0,tint=1.0,rim=1.0,rimW=1.0,db=1.0,gc=1.0,customBlur=0,customTint=0",
                    "fluid_cloud\t0.0\tcustom\tblurRadius=4,refract=1.0,bevel=1.6,disp=0.0,sat=1.0,tint=1.0,rim=1.0,rimW=1.0,db=1.0,gc=1.0,customBlur=0,customTint=0",
                    "control_center\t0.0\tcustom\tblurRadius=1,refract=1.0,bevel=1.6,disp=0.0,sat=1.4,tint=1.0,rim=0.6,rimW=1.0,db=1.0,gc=1.0,customBlur=1,customTint=0",
                ).joinToString("\n"),
            )

        /** The same as settings, for the reset value of each option. */
        val DEFAULTS: PanelSettings by lazy { fromValues(DEFAULT_VALUES) }

        /** Both sides share this format: prefixed values plus the unprefixed master switch. */
        fun fromPreferences(all: Map<String, *>): PanelSettings {
            // Defaults are not stored.
            val values = HashMap<String, Any?>(DEFAULT_VALUES)
            for ((key, value) in all) if (key.startsWith(PREFIX)) values[key.substring(PREFIX.length)] = value
            values["enabled"] = all[MASTER_KEY] == true
            return fromValues(values)
        }

        /** The stored values that differ, with null for a value that returns to its default. */
        fun changes(before: PanelSettings, after: PanelSettings): Map<String, Any?> {
            val old = before.toValues()
            return after.toValues().filter { (key, value) -> old[key] != value }
                .entries.associate { (key, value) -> PREFIX + key to value.takeIf { it != DEFAULT_VALUES[key] } }
        }

        fun fromValues(p: Map<String, *>): PanelSettings {
            val legacyShowPct = p["show_volume_percentage"] as? Boolean ?: false
            return PanelSettings(
            p["enabled"] as? Boolean ?: true, p["size"] as? Float ?: 1f,
            p["tint"] as? Float ?: 0.22f, (p["tone"] as? Float ?: 0f).coerceIn(-1f, 1f),
            p["ringer_button"] as? Boolean ?: true, p["dnd_button"] as? Boolean ?: true,
            p["headset_button"] as? Boolean ?: true, p["hide_labels"] as? Boolean ?: false,
            p["show_collapsed_volume_percentage"] as? Boolean ?: legacyShowPct,
            p["show_expanded_volume_percentage"] as? Boolean ?: legacyShowPct,
            (p["volume_percentage_opacity"] as? Float ?: DEFAULT_VOLUME_PERCENTAGE_OPACITY).coerceIn(0f, 1f),
            p["show_control_center_volume_percentage"] as? Boolean ?: false,
            p["show_control_center_brightness_percentage"] as? Boolean ?: false,
            (p["control_center_percentage_opacity"] as? Float ?: DEFAULT_VOLUME_PERCENTAGE_OPACITY).coerceIn(0f, 1f),
            p["volume_percentage_color"] as? Int,
            p["control_center_percentage_color"] as? Int,
            (p["control_center_slider_opacity"] as? Float ?: DEFAULT_CONTROL_CENTER_SLIDER_OPACITY).coerceIn(0f, 1f),
            (p["radius_scale"] as? Float ?: 1f).coerceIn(0f, 1f),
            (p["dark_tone"] as? Float ?: p["tone"] as? Float ?: 0f).coerceIn(-1f, 1f),
            (p["headset_modes"] as? Int ?: 14) and 15,
            p["auto_thin"] as? Boolean ?: true,
            p["left_side"] as? Boolean ?: false,
            p["block_app_volume"] as? Boolean ?: false,
            (p["portrait_position"] as? Float ?: 0f).coerceIn(-1f, 1f),
            (p["landscape_position"] as? Float ?: 0f).coerceIn(-1f, 1f),
            Log.INFO, // hook_log_level: the module log decides what it keeps
            p["border_highlight"] as? Boolean ?: true,
            (p["length_scale"] as? Float ?: 1f).coerceIn(0.8f, 1.2f),
            p["media_icon_color"] as? Int,
            p["ringer_icon_color"] as? Int,
            p["alarm_icon_color"] as? Int,
            p["notification_icon_color"] as? Int,
            p["hide_multi_app_volume"] as? Boolean ?: false,
            p["call_icon_color"] as? Int,
            p["liquid_glass_material"] as? Boolean ?: false,
            LiquidGlassStyle.fromKey(p["glass_style"] as? String),
            p["liquid_glass_tint"] as? Boolean ?: true,
            p["native_panel_tint"] as? Boolean ?: true,
            p["native_slider_tint"] as? Boolean ?: true,
            (p["native_slider_tone"] as? Float ?: 0f).coerceIn(-1f, 1f),
            (p["native_slider_dark_tone"] as? Float ?: 0f).coerceIn(-1f, 1f),
            (p["liquid_panel_tone"] as? Float ?: 0f).coerceIn(-1f, 1f),
            (p["liquid_panel_dark_tone"] as? Float ?: 0f).coerceIn(-1f, 1f),
            p["liquid_slider_tint"] as? Boolean ?: true,
            (p["liquid_slider_tone"] as? Float ?: 0f).coerceIn(-1f, 1f),
            (p["liquid_slider_dark_tone"] as? Float ?: 0f).coerceIn(-1f, 1f),
            (p["dispersion"] as? Float ?: DEFAULT_DISPERSION).coerceIn(0f, 1f),
            (p["native_panel_opacity"] as? Float ?: DEFAULT_TINT_OPACITY).coerceIn(0f, 1f),
            (p["native_slider_opacity"] as? Float ?: DEFAULT_TINT_OPACITY).coerceIn(0f, 1f),
            (p["liquid_panel_opacity"] as? Float ?: DEFAULT_TINT_OPACITY).coerceIn(0f, 1f),
            (p["liquid_slider_opacity"] as? Float ?: DEFAULT_TINT_OPACITY).coerceIn(0f, 1f),
            p["notification_liquid_glass"] as? Boolean ?: false,
            p["heads_up_liquid_glass"] as? Boolean ?: false,
            p["fluid_cloud_liquid_glass"] as? Boolean ?: false,
            p["fluid_cloud_top_gradient"] as? Boolean ?: true,
            p["control_center_liquid_glass"] as? Boolean ?: false,
            p["control_center_top_buttons_glass"] as? Boolean ?: true,
            p["control_center_sliders_and_devices_glass"] as? Boolean ?: true,
            p["control_center_secondary_pages_glass"] as? Boolean ?: true,
            p["hide_control_center_edit_button"] as? Boolean ?: false,
            p["hide_control_center_settings_button"] as? Boolean ?: false,
            p["lockscreen_liquid_glass"] as? Boolean ?: false,
            p["lockscreen_clock_liquid_glass"] as? Boolean ?: false,
            p["launcher_liquid_glass"] as? Boolean ?: false,
            p["recents_liquid_glass"] as? Boolean ?: false,
            (p["shade_overlay_tone"] as? Float ?: 0f).coerceIn(-1f, 1f),
            (p["shade_overlay_opacity"] as? Float ?: DEFAULT_TINT_OPACITY).coerceIn(0f, 1f),
            (p["shade_blur_scale"] as? Float ?: DEFAULT_TINT_OPACITY).coerceIn(0f, 1f),
            p["shade_glass_white_veil"] as? Boolean ?: true,
            (p["shade_backdrop_opacity"] as? Float ?: DEFAULT_TINT_OPACITY).coerceIn(0f, 1f),
            (p["glass_corner_radius_dp"] as? Int ?: 0).coerceIn(0, MAX_GLASS_RADIUS_DP),
            GlassBlurFps.fromFps(p["glass_blur_fps"] as? Int ?: 60).fps,
            GlassOpticalPreset.normalizeKey(p["ios27_preset"] as? String),
            p["ios27_custom_params"] as? String ?: "",
            p["ios27_saved_presets"] as? String ?: "",
            p["scoped_glass_configs"] as? String ?: "",
            (p["recents_backdrop_tone"] as? Float ?: 0f).coerceIn(-1f, 1f),
            (p["recents_backdrop_opacity"] as? Float ?: DEFAULT_TINT_OPACITY).coerceIn(0f, 1f),
            (p["recents_backdrop_blur_scale"] as? Float ?: DEFAULT_TINT_OPACITY).coerceIn(0f, 1f),
            p["glass_continuous_corners"] as? Boolean ?: false,
            p["glass_touch_glow"] as? Boolean ?: false,
            p["glass_press_deform"] as? Boolean ?: false,
            true, // mochi_glass_engine
            (p["mochi_glass_strength"] as? Float ?: DEFAULT_MOCHI_STRENGTH).coerceIn(0f, 1f),
            p["mochi_adaptive"] as? Boolean ?: false,
            p["mochi_tilt_light"] as? Boolean ?: false,
            p["mochi_materialize"] as? Boolean ?: false,
            (p["mochi_dark_tint"] as? Float ?: DEFAULT_MOCHI_DARK_TINT).coerceIn(0f, 1f),
            p["glass_light_spread"] as? Boolean ?: false,
            p["slider_sparkles"] as? Boolean ?: false,
            p["plane_flight"] as? Boolean ?: false,
        )
        }
    }

    /** Stored form without the master switch. [fromValues] reads the same keys. */
    fun toValues(): Map<String, Any?> = linkedMapOf(
        "size" to size,
        "tint" to tint,
        "tone" to tone,
        "dark_tone" to darkTone,
        "ringer_button" to ringerButton,
        "dnd_button" to dndButton,
        "headset_button" to headsetButton,
        "hide_labels" to hideLabels,
        "show_collapsed_volume_percentage" to showCollapsedVolumePercentage,
        "show_expanded_volume_percentage" to showExpandedVolumePercentage,
        "volume_percentage_opacity" to volumePercentageOpacity,
        "show_control_center_volume_percentage" to showControlCenterVolumePercentage,
        "show_control_center_brightness_percentage" to showControlCenterBrightnessPercentage,
        "control_center_percentage_opacity" to controlCenterPercentageOpacity,
        "volume_percentage_color" to volumePercentageColor,
        "control_center_percentage_color" to controlCenterPercentageColor,
        "control_center_slider_opacity" to controlCenterSliderOpacity,
        "radius_scale" to radiusScale,
        "headset_modes" to headsetModes,
        "auto_thin" to autoThin,
        "left_side" to leftSide,
        "block_app_volume" to blockAppVolume,
        "portrait_position" to portraitPosition,
        "landscape_position" to landscapePosition,
        "border_highlight" to borderHighlight,
        "length_scale" to lengthScale,
        "media_icon_color" to mediaIconColor,
        "ringer_icon_color" to ringerIconColor,
        "alarm_icon_color" to alarmIconColor,
        "notification_icon_color" to notificationIconColor,
        "call_icon_color" to callIconColor,
        "hide_multi_app_volume" to hideMultiAppVolume,
        "liquid_glass_material" to liquidGlassMaterial,
        "glass_style" to glassStyle.key,
        "liquid_glass_tint" to liquidGlassTint,
        "native_panel_tint" to nativePanelTint,
        "native_slider_tint" to nativeSliderTint,
        "native_slider_tone" to nativeSliderTone,
        "native_slider_dark_tone" to nativeSliderDarkTone,
        "liquid_panel_tone" to liquidPanelTone,
        "liquid_panel_dark_tone" to liquidPanelDarkTone,
        "liquid_slider_tint" to liquidSliderTint,
        "liquid_slider_tone" to liquidSliderTone,
        "liquid_slider_dark_tone" to liquidSliderDarkTone,
        "dispersion" to dispersion,
        "native_panel_opacity" to nativePanelOpacity,
        "native_slider_opacity" to nativeSliderOpacity,
        "liquid_panel_opacity" to liquidPanelOpacity,
        "liquid_slider_opacity" to liquidSliderOpacity,
        "notification_liquid_glass" to notificationLiquidGlass,
        "heads_up_liquid_glass" to headsUpLiquidGlass,
        "fluid_cloud_liquid_glass" to fluidCloudLiquidGlass,
        "fluid_cloud_top_gradient" to fluidCloudTopGradient,
        "control_center_liquid_glass" to controlCenterLiquidGlass,
        "control_center_top_buttons_glass" to controlCenterTopButtonsGlass,
        "control_center_sliders_and_devices_glass" to controlCenterSlidersAndDevicesGlass,
        "control_center_secondary_pages_glass" to controlCenterSecondaryPagesGlass,
        "hide_control_center_edit_button" to hideControlCenterEditButton,
        "hide_control_center_settings_button" to hideControlCenterSettingsButton,
        "lockscreen_liquid_glass" to lockscreenLiquidGlass,
        "lockscreen_clock_liquid_glass" to lockscreenClockLiquidGlass,
        "launcher_liquid_glass" to launcherLiquidGlass,
        "recents_liquid_glass" to recentsLiquidGlass,
        "shade_overlay_tone" to shadeOverlayTone,
        "shade_overlay_opacity" to shadeOverlayOpacity,
        "shade_blur_scale" to shadeBlurScale,
        "shade_glass_white_veil" to shadeGlassWhiteVeil,
        "shade_backdrop_opacity" to shadeBackdropOpacity,
        "glass_corner_radius_dp" to glassCornerRadiusDp,
        "glass_blur_fps" to glassBlurFps,
        "ios27_preset" to ios27Preset,
        "ios27_custom_params" to ios27CustomParams,
        "ios27_saved_presets" to ios27SavedPresets,
        "scoped_glass_configs" to scopedGlassConfigs,
        "recents_backdrop_tone" to recentsBackdropTone,
        "recents_backdrop_opacity" to recentsBackdropOpacity,
        "recents_backdrop_blur_scale" to recentsBackdropBlurScale,
        "glass_continuous_corners" to glassContinuousCorners,
        "glass_touch_glow" to glassTouchGlow,
        "glass_press_deform" to glassPressDeform,
        "mochi_glass_strength" to mochiGlassStrength,
        "mochi_adaptive" to mochiAdaptive,
        "mochi_tilt_light" to mochiTiltLight,
        "mochi_materialize" to mochiMaterialize,
        "mochi_dark_tint" to mochiDarkTint,
        "glass_light_spread" to glassLightSpread,
        "slider_sparkles" to sliderSparkles,
        "plane_flight" to planeFlight,
    )
}
