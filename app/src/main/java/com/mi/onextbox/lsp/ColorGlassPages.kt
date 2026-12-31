package com.mi.onextbox.lsp

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.StringRes
import com.mi.onextbox.R
import com.mi.onextbox.ui.screens.FeaturePageMode
import dev.glass.soundbar.EarphoneMode
import dev.glass.soundbar.GlassBlurFps
import dev.glass.soundbar.GlassOpticalParams
import dev.glass.soundbar.GlassOpticalPreset
import dev.glass.soundbar.LiquidGlassFeature
import dev.glass.soundbar.LiquidGlassParams
import dev.glass.soundbar.LiquidGlassSurfaceRole
import dev.glass.soundbar.PanelSettings
import dev.glass.soundbar.VolumeIconStream
import kotlin.math.roundToInt

/**
 * One row of a glass page. The app page and the Settings add-on both draw this list, so an option
 * can't exist in only one of them. Each row carries the settings that its change leads to.
 */
internal sealed interface GlassRow {
    /** Starts a new card. */
    data class Section(val title: String) : GlassRow
    class Toggle(val key: String, val title: String, val checked: Boolean, val summary: String = "",
        val page: FeaturePageMode? = null, val update: (Boolean) -> PanelSettings) : GlassRow
    /** Whole steps; [divisor] places the decimal point. [update] gets [reset] when the row is restored. */
    class Slider(val key: String, val title: String, val value: Int, val range: IntRange, val default: Int,
        val unit: String = "%", val divisor: Int = 1, val reset: Int = default, val zeroIsDefault: Boolean = false,
        val summary: String = "", val enabled: Boolean = true, val update: (Int) -> PanelSettings) : GlassRow
    class Choice(val key: String, val title: String, val labels: List<String>, val selected: Int,
        val update: (Int) -> PanelSettings) : GlassRow
    class Color(val key: String, val title: String, val color: Int?, val update: (Int?) -> PanelSettings) : GlassRow
    class Page(val mode: FeaturePageMode, val title: String, val summary: String = "") : GlassRow
    class Action(val key: String, val title: String, val confirm: String? = null, val update: () -> PanelSettings) : GlassRow
    class TextInput(val key: String, val title: String, val hint: String, val update: (String) -> PanelSettings) : GlassRow
    class HeadsUpTest(val title: String) : GlassRow
}

/** Op15-c2s "기능" tab and its detail pages, without the master switch. */
internal class ColorGlassPages(private val settings: PanelSettings, private val night: Boolean,
    private val string: (id: Int, args: Array<out Any>) -> String) {
    constructor(context: Context, settings: PanelSettings) : this(settings,
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES,
        { id, args -> context.getString(id, *args) })

    private val rows = mutableListOf<GlassRow>()
    private fun s(@StringRes id: Int, vararg args: Any) = string(id, args)

    fun rows(mode: FeaturePageMode): List<GlassRow> {
        rows.clear()
        when (mode) {
            FeaturePageMode.SoftLightGlass -> main()
            FeaturePageMode.LiquidGlass -> material(null)
            FeaturePageMode.GlassVolume -> volume()
            FeaturePageMode.GlassVolumeTone -> volumeTone()
            FeaturePageMode.GlassNotification -> notification()
            FeaturePageMode.GlassHeadsUp -> headsUp()
            FeaturePageMode.GlassFluidCloud -> fluidCloud()
            FeaturePageMode.GlassControlCenter -> controlCenter()
            FeaturePageMode.GlassLockscreen -> lockscreen()
            FeaturePageMode.GlassLauncher -> launcher()
            FeaturePageMode.GlassRecents -> recents()
            else -> Unit
        }
        return rows.toList()
    }

    private fun section(@StringRes title: Int) { rows += GlassRow.Section(s(title)) }

    private fun toggle(key: String, @StringRes title: Int, checked: Boolean, page: FeaturePageMode? = null,
        summary: String = "", update: (Boolean) -> PanelSettings) {
        rows += GlassRow.Toggle(key, s(title), checked, summary, page, update)
    }

    /** 0..1 stored, shown as a percentage. */
    private fun percent(key: String, @StringRes title: Int, value: Float, default: Float,
        range: IntRange = 0..100, update: (Float) -> PanelSettings) {
        rows += GlassRow.Slider(key, s(title), (value * 100f).roundToInt().coerceIn(range), range,
            (default * 100f).roundToInt()) { update(it / 100f) }
    }

    /** -1..1 stored: a shade or a position with its middle at zero. */
    private fun centred(key: String, @StringRes title: Int, value: Float, update: (Float) -> PanelSettings) =
        percent(key, title, value, 0f, -100..100, update)

    private fun main() {
        section(R.string.cg_switches)
        volumeSwitch(FeaturePageMode.GlassVolume)
        notificationSwitch(FeaturePageMode.GlassNotification)
        headsUpSwitch(FeaturePageMode.GlassHeadsUp)
        fluidCloudSwitch(FeaturePageMode.GlassFluidCloud)
        controlCenterSwitch(FeaturePageMode.GlassControlCenter)
        lockscreenSwitch(FeaturePageMode.GlassLockscreen)
        launcherSwitch(FeaturePageMode.GlassLauncher)
        recentsSwitch(FeaturePageMode.GlassRecents)

        section(R.string.cg_parameters)
        rows += GlassRow.Choice("glass_blur_fps", s(R.string.cg_sampling_rate),
            listOf(s(R.string.cg_sampling_static), "30 Hz", "60 Hz", "120 Hz"),
            GlassBlurFps.fromFps(settings.glassBlurFps).ordinal) { settings.copy(glassBlurFps = GlassBlurFps.entries[it].fps) }
        rows += GlassRow.Page(FeaturePageMode.LiquidGlass, s(R.string.cg_liquid_glass), s(level(settings)))
        rows += GlassRow.Slider("glass_corner_radius_dp", s(R.string.cg_corner_radius), settings.glassCornerRadiusDp,
            0..PanelSettings.MAX_GLASS_RADIUS_DP, 0, unit = " dp", zeroIsDefault = true) { settings.copy(glassCornerRadiusDp = it) }

        section(R.string.cg_ios_effects)
        percent("mochi_glass_strength", R.string.cg_mochi_strength, settings.mochiGlassStrength,
            PanelSettings.DEFAULTS.mochiGlassStrength) { settings.copy(mochiGlassStrength = it) }
        percent("mochi_dark_tint", R.string.cg_mochi_dark_tint, settings.mochiDarkTint,
            PanelSettings.DEFAULTS.mochiDarkTint) { settings.copy(mochiDarkTint = it) }
        toggle("glass_touch_glow", R.string.cg_touch_glow, settings.glassTouchGlow) { settings.copy(glassTouchGlow = it) }
        toggle("glass_press_deform", R.string.cg_press_deform, settings.glassPressDeform) { settings.copy(glassPressDeform = it) }
        toggle("mochi_adaptive", R.string.cg_mochi_adaptive, settings.mochiAdaptive) { settings.copy(mochiAdaptive = it) }
        toggle("mochi_tilt_light", R.string.cg_mochi_tilt, settings.mochiTiltLight) { settings.copy(mochiTiltLight = it) }
        toggle("mochi_materialize", R.string.cg_mochi_materialize, settings.mochiMaterialize) { settings.copy(mochiMaterialize = it) }
    }

    private fun volumeSwitch(page: FeaturePageMode? = null) =
        toggle("liquid_glass_material", R.string.cg_volume, settings.liquidGlassMaterial, page) { settings.copy(liquidGlassMaterial = it) }
    private fun notificationSwitch(page: FeaturePageMode? = null) =
        toggle("notification_liquid_glass", R.string.cg_notification, settings.notificationLiquidGlass, page) { settings.copy(notificationLiquidGlass = it) }
    private fun headsUpSwitch(page: FeaturePageMode? = null) =
        toggle("heads_up_liquid_glass", R.string.cg_heads_up, settings.headsUpLiquidGlass, page) { settings.copy(headsUpLiquidGlass = it) }
    private fun fluidCloudSwitch(page: FeaturePageMode? = null) =
        toggle("fluid_cloud_liquid_glass", R.string.cg_fluid_cloud, settings.fluidCloudLiquidGlass, page) { settings.copy(fluidCloudLiquidGlass = it) }
    private fun controlCenterSwitch(page: FeaturePageMode? = null) =
        toggle("control_center_liquid_glass", R.string.cg_control_center, settings.controlCenterLiquidGlass, page) { settings.copy(controlCenterLiquidGlass = it) }
    private fun lockscreenSwitch(page: FeaturePageMode? = null) =
        toggle("lockscreen_liquid_glass", R.string.cg_lockscreen, settings.lockscreenLiquidGlass, page) { settings.copy(lockscreenLiquidGlass = it) }
    private fun launcherSwitch(page: FeaturePageMode? = null) =
        toggle("launcher_liquid_glass", R.string.cg_launcher, settings.launcherLiquidGlass, page) { settings.copy(launcherLiquidGlass = it) }
    private fun recentsSwitch(page: FeaturePageMode? = null) =
        toggle("recents_liquid_glass", R.string.cg_recents, settings.recentsLiquidGlass, page) { settings.copy(recentsLiquidGlass = it) }

    private fun volume() {
        volumeSwitch()
        section(R.string.cg_material)
        val panel = settings.panelTintEnabled()
        val slider = settings.sliderTintEnabled()
        rows += GlassRow.Page(FeaturePageMode.GlassVolumeTone, s(R.string.cg_tone), when {
            panel && slider -> ""
            panel -> s(R.string.cg_tone_panel_only)
            slider -> s(R.string.cg_tone_slider_only)
            else -> s(R.string.cg_tone_off)
        })
        // Only the stock material has this moving outline.
        if (!settings.liquidGlassMaterial) toggle("border_highlight", R.string.cg_border_highlight, settings.borderHighlight) {
            settings.copy(borderHighlight = it)
        }

        section(R.string.cg_adjustments)
        percent("radius_scale", R.string.cg_panel_radius, settings.radiusScale, 1f) { settings.copy(radiusScale = it) }
        percent("length_scale", R.string.cg_length, settings.lengthScale, 1f, 80..120) { settings.copy(lengthScale = it) }
        centred("portrait_position", R.string.cg_portrait_position, settings.portraitPosition) { settings.copy(portraitPosition = it) }
        centred("landscape_position", R.string.cg_landscape_position, settings.landscapePosition) { settings.copy(landscapePosition = it) }

        section(R.string.cg_display)
        toggle("auto_thin", R.string.cg_disable_auto_thin, !settings.autoThin) { settings.copy(autoThin = !it) }
        toggle("hide_labels", R.string.cg_hide_labels, settings.hideLabels) { settings.copy(hideLabels = it) }
        toggle("show_collapsed_volume_percentage", R.string.cg_collapsed_percentage, settings.showCollapsedVolumePercentage) {
            settings.copy(showCollapsedVolumePercentage = it)
        }
        toggle("show_expanded_volume_percentage", R.string.cg_expanded_percentage, settings.showExpandedVolumePercentage) {
            settings.copy(showExpandedVolumePercentage = it)
        }
        if (settings.showCollapsedVolumePercentage || settings.showExpandedVolumePercentage) {
            percent("volume_percentage_opacity", R.string.cg_volume_percentage_opacity, settings.volumePercentageOpacity, 1f) {
                settings.copy(volumePercentageOpacity = it)
            }
            rows += GlassRow.Color("volume_percentage_color", s(R.string.cg_volume_percentage_color), settings.volumePercentageColor) {
                settings.copy(volumePercentageColor = it)
            }
        }
        toggle("hide_multi_app_volume", R.string.cg_hide_multi_app, settings.hideMultiAppVolume) { settings.copy(hideMultiAppVolume = it) }
        toggle("left_side", R.string.cg_left_side, settings.leftSide) { settings.copy(leftSide = it) }
        toggle("block_app_volume", R.string.cg_block_app_volume, settings.blockAppVolume,
            summary = s(R.string.cg_block_app_volume_hint)) { settings.copy(blockAppVolume = it) }

        section(R.string.cg_shortcuts)
        toggle("ringer_button", R.string.cg_shortcut_ringer, settings.ringerButton) { settings.copy(ringerButton = it) }
        toggle("dnd_button", R.string.shortcut_dnd, settings.dndButton) { settings.copy(dndButton = it) }
        toggle("headset_button", R.string.cg_shortcut_headset, settings.headsetButton) { settings.copy(headsetButton = it) }

        section(R.string.cg_headset_modes)
        EarphoneMode.entries.forEach { mode ->
            toggle("headset_modes_${mode.bit}", mode.titleRes, settings.headsetModes and mode.bit != 0) {
                settings.copy(headsetModes = if (it) settings.headsetModes or mode.bit else settings.headsetModes and mode.bit.inv())
            }
        }

        section(R.string.cg_icon_colors)
        VolumeIconStream.entries.forEach { stream ->
            rows += GlassRow.Color(stream.key, s(stream.titleRes), stream.color(settings)) { stream.withColor(settings, it) }
        }
        material(LiquidGlassFeature.VOLUME_PANEL)
    }

    /** The liquid and the stock material keep separate colours, and the page edits the one in use. */
    private fun volumeTone() {
        val liquid = settings.liquidGlassMaterial
        val name = s(if (liquid) R.string.cg_mode_liquid else R.string.cg_mode_native)
        rows += GlassRow.Section(s(R.string.cg_tone_panel, name))
        toggle("panel_tint", R.string.cg_enable_tint, settings.panelTintEnabled()) {
            if (liquid) settings.copy(liquidGlassTint = it) else settings.copy(nativePanelTint = it)
        }
        if (settings.panelTintEnabled()) {
            percent("panel_opacity", R.string.cg_opacity, settings.panelTintOpacity(), PanelSettings.DEFAULT_TINT_OPACITY) {
                if (liquid) settings.copy(liquidPanelOpacity = it) else settings.copy(nativePanelOpacity = it)
            }
            centred("panel_light", R.string.cg_light_mode, if (liquid) settings.liquidPanelTone else settings.tone) {
                if (liquid) settings.copy(liquidPanelTone = it) else settings.copy(tone = it)
            }
            centred("panel_dark", R.string.cg_dark_mode, if (liquid) settings.liquidPanelDarkTone else settings.darkTone) {
                if (liquid) settings.copy(liquidPanelDarkTone = it) else settings.copy(darkTone = it)
            }
        }
        rows += GlassRow.Section(s(R.string.cg_tone_slider, name))
        toggle("slider_tint", R.string.cg_enable_tint, settings.sliderTintEnabled()) {
            if (liquid) settings.copy(liquidSliderTint = it) else settings.copy(nativeSliderTint = it)
        }
        if (settings.sliderTintEnabled()) {
            percent("slider_opacity", R.string.cg_opacity, settings.sliderTintOpacity(), PanelSettings.DEFAULT_TINT_OPACITY) {
                if (liquid) settings.copy(liquidSliderOpacity = it) else settings.copy(nativeSliderOpacity = it)
            }
            centred("slider_light", R.string.cg_light_mode, if (liquid) settings.liquidSliderTone else settings.nativeSliderTone) {
                if (liquid) settings.copy(liquidSliderTone = it) else settings.copy(nativeSliderTone = it)
            }
            centred("slider_dark", R.string.cg_dark_mode, if (liquid) settings.liquidSliderDarkTone else settings.nativeSliderDarkTone) {
                if (liquid) settings.copy(liquidSliderDarkTone = it) else settings.copy(nativeSliderDarkTone = it)
            }
        }
    }

    private fun shadeBackdrop() {
        section(R.string.cg_shared_backdrop)
        centred("shade_overlay_tone", R.string.cg_backdrop_tone, settings.shadeOverlayTone) { settings.copy(shadeOverlayTone = it) }
        percent("shade_backdrop_opacity", R.string.cg_backdrop_opacity, settings.shadeBackdropOpacity,
            PanelSettings.DEFAULTS.shadeBackdropOpacity) { settings.copy(shadeBackdropOpacity = it) }
        percent("shade_blur_scale", R.string.cg_backdrop_blur, settings.shadeBlurScale,
            PanelSettings.DEFAULTS.shadeBlurScale) { settings.copy(shadeBlurScale = it) }
    }

    private fun notification() {
        notificationSwitch()
        shadeBackdrop()
        material(LiquidGlassFeature.NOTIFICATION)
    }

    private fun headsUp() {
        headsUpSwitch()
        rows += GlassRow.HeadsUpTest(s(R.string.cg_heads_up_test))
        material(LiquidGlassFeature.HEADS_UP)
    }

    private fun fluidCloud() {
        fluidCloudSwitch()
        toggle("fluid_cloud_top_gradient", R.string.cg_fluid_cloud_gradient, settings.fluidCloudTopGradient) {
            settings.copy(fluidCloudTopGradient = it)
        }
        material(LiquidGlassFeature.FLUID_CLOUD)
    }

    private fun controlCenter() {
        controlCenterSwitch()
        if (settings.controlCenterLiquidGlass) {
            toggle("control_center_top_buttons_glass", R.string.cg_cc_top_buttons, settings.controlCenterTopButtonsGlass) {
                settings.copy(controlCenterTopButtonsGlass = it)
            }
            toggle("control_center_sliders_and_devices_glass", R.string.cg_cc_sliders_devices, settings.controlCenterSlidersAndDevicesGlass) {
                settings.copy(controlCenterSlidersAndDevicesGlass = it)
            }
            toggle("control_center_secondary_pages_glass", R.string.cg_cc_secondary, settings.controlCenterSecondaryPagesGlass) {
                settings.copy(controlCenterSecondaryPagesGlass = it)
            }
        }
        // These work on the stock material as well.
        section(R.string.cg_light_effects)
        toggle("glass_light_spread", R.string.cg_light_spread, settings.glassLightSpread) { settings.copy(glassLightSpread = it) }
        toggle("slider_sparkles", R.string.cg_slider_sparkles, settings.sliderSparkles) { settings.copy(sliderSparkles = it) }
        toggle("plane_flight", R.string.cg_plane_flight, settings.planeFlight) { settings.copy(planeFlight = it) }
        shadeBackdrop()
        section(R.string.cg_cc_header)
        toggle("hide_control_center_edit_button", R.string.cg_cc_hide_edit, settings.hideControlCenterEditButton) {
            settings.copy(hideControlCenterEditButton = it)
        }
        toggle("hide_control_center_settings_button", R.string.cg_cc_hide_settings, settings.hideControlCenterSettingsButton) {
            settings.copy(hideControlCenterSettingsButton = it)
        }
        section(R.string.cg_cc_sliders)
        toggle("show_control_center_brightness_percentage", R.string.cg_cc_brightness_percentage,
            settings.showControlCenterBrightnessPercentage) { settings.copy(showControlCenterBrightnessPercentage = it) }
        toggle("show_control_center_volume_percentage", R.string.cg_cc_volume_percentage,
            settings.showControlCenterVolumePercentage) { settings.copy(showControlCenterVolumePercentage = it) }
        if (settings.showControlCenterBrightnessPercentage || settings.showControlCenterVolumePercentage) {
            percent("control_center_percentage_opacity", R.string.cg_cc_percentage_opacity, settings.controlCenterPercentageOpacity, 1f) {
                settings.copy(controlCenterPercentageOpacity = it)
            }
            rows += GlassRow.Color("control_center_percentage_color", s(R.string.cg_cc_percentage_color), settings.controlCenterPercentageColor) {
                settings.copy(controlCenterPercentageColor = it)
            }
        }
        percent("control_center_slider_opacity", R.string.cg_cc_slider_opacity, settings.controlCenterSliderOpacity, 1f) {
            settings.copy(controlCenterSliderOpacity = it)
        }
        material(LiquidGlassFeature.CONTROL_CENTER)
    }

    private fun lockscreen() {
        lockscreenSwitch()
        material(LiquidGlassFeature.LOCKSCREEN)
    }

    private fun launcher() {
        launcherSwitch()
        material(LiquidGlassFeature.LAUNCHER)
    }

    private fun recents() {
        recentsSwitch()
        section(R.string.cg_recents_backdrop)
        centred("recents_backdrop_tone", R.string.cg_backdrop_tone, settings.recentsBackdropTone) { settings.copy(recentsBackdropTone = it) }
        percent("recents_backdrop_opacity", R.string.cg_backdrop_opacity, settings.recentsBackdropOpacity,
            PanelSettings.DEFAULT_TINT_OPACITY) { settings.copy(recentsBackdropOpacity = it) }
        percent("recents_backdrop_blur_scale", R.string.cg_backdrop_blur, settings.recentsBackdropBlurScale,
            PanelSettings.DEFAULT_TINT_OPACITY) { settings.copy(recentsBackdropBlurScale = it) }
        material(LiquidGlassFeature.RECENTS)
    }

    @StringRes private fun level(scoped: PanelSettings): Int = when {
        scoped.shadeOverlayOpacity < 0.48f -> R.string.cg_level_clear
        scoped.shadeOverlayOpacity > 0.52f -> R.string.cg_level_tinted
        else -> R.string.cg_default
    }

    /** The glass itself, for every surface or, with [feature], for one that has its own version. */
    private fun material(feature: LiquidGlassFeature?) {
        val own = feature != null && settings.hasFeatureOverride(feature)
        val scoped = if (feature == null) settings else settings.forFeature(feature)
        val defaults = PanelSettings.DEFAULTS.let { if (feature == null) it else it.forFeature(feature) }
        fun keep(next: PanelSettings) = if (feature == null) next else settings.withFeatureConfig(feature, next)
        rows += GlassRow.Section(s(R.string.cg_liquid_glass))
        if (feature != null) {
            toggle("own_glass", R.string.cg_own_glass, own, summary = if (own) "" else s(R.string.cg_follow_global)) {
                if (it) settings.withFeatureConfig(feature, settings) else settings.withoutFeatureConfig(feature)
            }
            if (!own) return
        }
        val optical = scoped.effectiveOpticalParams()
        rows += GlassRow.Slider("tint_level", s(R.string.cg_level), (scoped.shadeOverlayOpacity * 100f).roundToInt(), 0..100,
            (defaults.shadeOverlayOpacity * 100f).roundToInt(),
            enabled = !optical.overridesOuterTintSlider,
            summary = s(if (optical.overridesOuterTintSlider) R.string.cg_level_locked else R.string.cg_level_hint)) {
            keep(scoped.withOuterTintLevel(LiquidGlassParams.releaseSnapIos27TintLevel(it / 100f)))
        }

        section(R.string.cg_presets)
        val saved = scoped.savedOpticalPresets()
        val keys = listOf(GlassOpticalPreset.DEFAULT.key, GlassOpticalPreset.CUSTOM.key) + saved.map { it.presetKey }
        val active = scoped.activeOpticalPresetKey()
        rows += GlassRow.Choice("preset", s(R.string.cg_presets),
            listOf(s(R.string.cg_default), s(R.string.cg_preset_custom)) + saved.map { it.name },
            keys.indexOf(active).coerceAtLeast(0)) { keep(scoped.withOpticalPresetKey(key = keys[it])) }
        rows += GlassRow.TextInput("preset_save", s(R.string.cg_preset_save), s(R.string.cg_preset_name)) {
            keep(scoped.withSavedOpticalPreset(name = it, params = optical))
        }
        saved.firstOrNull { it.presetKey == active }?.let { preset ->
            rows += GlassRow.Action("preset_delete", s(R.string.cg_preset_delete), s(R.string.cg_preset_delete_confirm, preset.name)) {
                keep(scoped.withoutSavedOpticalPreset(id = preset.id))
            }
        }

        section(R.string.cg_optics)
        fun optic(key: String, @StringRes title: Int, value: Float, range: IntRange, default: Float, change: (Float) -> GlassOpticalParams) {
            rows += GlassRow.Slider("optic_$key", s(title), (value * 100f).roundToInt().coerceIn(range), range,
                (default * 100f).roundToInt(), unit = "", divisor = 100) {
                keep(scoped.withCustomOpticalParams(params = change(it / 100f)))
            }
        }
        val linkedBlur = LiquidGlassParams.linkedBlurRadius(scoped.shadeOverlayOpacity)
        val linkedTint = LiquidGlassParams.ios27TintProfile(scoped.shadeOverlayOpacity, night, LiquidGlassSurfaceRole.PANEL).veilAlpha
        rows += GlassRow.Slider("optic_blur", s(R.string.cg_optic_blur), optical.blurRadius, 1..80, linkedBlur, unit = " px", reset = LINKED) {
            keep(scoped.withCustomOpticalParams(params =
                if (it == LINKED) optical.resetBlur().resolveBlur(level = scoped.shadeOverlayOpacity)
                else optical.copy(blurRadius = it, customBlur = true)))
        }
        optic("refraction", R.string.cg_optic_refraction, optical.refractionScale, 0..200, 1f) { optical.copy(refractionScale = it) }
        optic("bevel", R.string.cg_optic_bevel, optical.bevelScale, 30..300, 1.6f) { optical.copy(bevelScale = it) }
        optic("dispersion", R.string.cg_optic_dispersion, optical.dispersionScale, 0..150, 0f) { optical.copy(dispersionScale = it) }
        optic("saturation", R.string.cg_optic_saturation, optical.saturationScale, 50..180, 1f) { optical.copy(saturationScale = it) }
        rows += GlassRow.Slider("optic_tint", s(R.string.cg_optic_tint), (optical.resolvedTintAlpha(linkedTint) * 100f).roundToInt(), 0..95,
            (linkedTint * 100f).roundToInt(), reset = LINKED) {
            keep(scoped.withCustomOpticalParams(params =
                if (it == LINKED) optical.linkedTint() else optical.copy(tintAlphaScale = it / 100f, customTint = true)))
        }
        optic("rim", R.string.cg_optic_rim, optical.rimScale, 0..200, 1f) { optical.copy(rimScale = it) }
        optic("rim_width", R.string.cg_optic_rim_width, optical.rimWidthScale, 40..220, 1f) { optical.copy(rimWidthScale = it) }
        optic("brightness", R.string.cg_optic_brightness, optical.depthOrBrightness, 80..125, 1f) { optical.copy(depthOrBrightness = it) }
        optic("contrast", R.string.cg_optic_contrast, optical.glowOrContrast, 0..200, 1f) { optical.copy(glowOrContrast = it) }
    }

    companion object {
        /** Reset value of a slider that otherwise follows the clear-to-tinted level. */
        const val LINKED = -1

        val subPages = listOf(FeaturePageMode.LiquidGlass, FeaturePageMode.GlassVolume, FeaturePageMode.GlassVolumeTone,
            FeaturePageMode.GlassNotification, FeaturePageMode.GlassHeadsUp, FeaturePageMode.GlassFluidCloud,
            FeaturePageMode.GlassControlCenter, FeaturePageMode.GlassLockscreen, FeaturePageMode.GlassLauncher,
            FeaturePageMode.GlassRecents)
        val pages = listOf(FeaturePageMode.SoftLightGlass) + subPages

        @StringRes fun title(mode: FeaturePageMode): Int = when (mode) {
            FeaturePageMode.LiquidGlass -> R.string.cg_liquid_glass
            FeaturePageMode.GlassVolume -> R.string.cg_volume
            FeaturePageMode.GlassVolumeTone -> R.string.cg_tone
            FeaturePageMode.GlassNotification -> R.string.cg_notification
            FeaturePageMode.GlassHeadsUp -> R.string.cg_heads_up
            FeaturePageMode.GlassFluidCloud -> R.string.cg_fluid_cloud
            FeaturePageMode.GlassControlCenter -> R.string.cg_control_center
            FeaturePageMode.GlassLockscreen -> R.string.cg_lockscreen
            FeaturePageMode.GlassLauncher -> R.string.cg_launcher
            FeaturePageMode.GlassRecents -> R.string.cg_recents
            else -> R.string.soft_light_glass_title
        }
    }
}
