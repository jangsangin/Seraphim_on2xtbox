package com.mi.onextbox.lsp

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import com.mi.onextbox.ui.common.AppLogStore
import android.provider.Settings
import android.view.WindowManager
import com.mi.onextbox.R
import com.mi.onextbox.lsp.SettingsAddonContract as C
import com.mi.onextbox.lsp.controlcentre.PanelSettings
import com.mi.onextbox.notipanel.A11yService
import com.mi.onextbox.notipanel.NotiListenerService
import com.mi.onextbox.notipanel.OverlayService
import com.mi.onextbox.notipanel.PermissionFixer
import com.mi.onextbox.notipanel.Prefs
import com.mi.onextbox.ui.common.restartScopePackages
import com.mi.onextbox.ui.common.AssistantScreenOption
import com.mi.onextbox.ui.common.applyAssistantScreenOption
import com.mi.onextbox.ui.common.queryAssistantScreenOption
import com.mi.onextbox.ui.screens.EnabledFeatureActions
import com.mi.onextbox.ui.screens.EnabledFeatureCatalog
import com.mi.onextbox.ui.screens.FeaturePageMode
import com.mi.onextbox.ui.screens.FeatureRestartPlan
import com.mi.onextbox.ui.screens.featureRestartPackages
import com.mi.onextbox.ui.screens.LauncherFeatureItems
import com.mi.onextbox.ui.screens.featurePageTitle
import com.mi.onextbox.ui.screens.FeatureNavEntry
import com.mi.onextbox.ui.screens.featureNavChildren
import com.mi.onextbox.ui.screens.featureNavMain
import com.mi.onextbox.ui.screens.folderTileSizeLabel
import com.mi.onextbox.ui.screens.railIconLabel
import com.mi.onextbox.ui.screens.systemCustomizationDefinition
import com.mi.onextbox.lsp.SystemCustomizationSettings as Custom
import com.mi.onextbox.lsp.LauncherIosMotionSettings as Motion
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import com.mi.onextbox.touch.TouchRateApplyResult
import com.mi.onextbox.touch.TouchRatePreset
import com.mi.onextbox.touch.TouchSamplingController
import com.mi.onextbox.touch.TouchSamplingPreferences
import com.mi.onextbox.touch.TouchSamplingState
import com.mi.onextbox.notifications.NotificationAppState
import com.mi.onextbox.notifications.NotificationAppTarget
import com.mi.onextbox.notifications.NotificationBatchClient
import com.mi.onextbox.notifications.NotificationBatchEngine
import com.mi.onextbox.notifications.NotificationBatchIssue
import com.mi.onextbox.notifications.NotificationBatchOperations
import com.mi.onextbox.notifications.NotificationMutation
import com.mi.onextbox.notifications.NotificationPermissionKind

/** One row of an add-on page; SettingsAddonHost maps each type to a stock COUI preference. */
internal sealed interface SettingsAddonRow {
    /** [compact]: a heading-less break drawn at half height (the main list's gap before COUI/도구/더보기). */
    data class Category(val title: String, val compact: Boolean = false) : SettingsAddonRow
    data class Switch(val key: String, val title: String, val summary: String, val checked: Boolean, val enabled: Boolean = true,
                      val icons: List<String> = emptyList()) : SettingsAddonRow
    /** Text field in a stock COUI dialog. */
    data class Input(val key: String, val title: String, val summary: String, val value: String, val hint: String = "") : SettingsAddonRow
    /** Colour with a swatch; picks from [choices] (label to #AARRGGBB, "" = default, C.COLOR_CUSTOM = type one). */
    data class Color(val key: String, val title: String, val summary: String, val value: String,
                     val choices: List<Pair<String, String>>) : SettingsAddonRow
    data class Choice(val key: String, val title: String, val summary: String, val labels: List<String>, val values: List<String>, val selected: String) : SettingsAddonRow
    data class Slider(val key: String, val title: String, val summary: String, val min: Int, val max: Int, val value: Int,
                      val unit: String = "", val default: Int = value, val format: String? = null,
                      val special: Pair<Int, String>? = null, val enabled: Boolean = true,
                      val step: Int = 1, val divisor: Int = 1, val trim: Boolean = false, val reset: Int? = null,
                      val labels: List<String>? = null) : SettingsAddonRow
    data class Page(val target: String, val title: String, val summary: String, val icons: List<String> = emptyList()) : SettingsAddonRow
    data class Link(val title: String, val summary: String, val intent: Intent) : SettingsAddonRow
    data class Action(val key: String, val title: String, val summary: String, val confirm: String? = null) : SettingsAddonRow
    data class Info(val title: String, val summary: String, val icons: List<String> = emptyList()) : SettingsAddonRow
    /** Image row: [pick] opens the gallery, else [image] (the saved artwork) opens in the crop editor at [crop]. */
    data class Artwork(val key: String, val title: String, val pick: Boolean, val image: String?, val crop: OtaCrop,
                       val classic: Boolean, val dialogTitle: String, val help: String, val error: String) : SettingsAddonRow
}

internal data class SettingsAddonResult(val ok: Boolean, val message: String? = null, val refresh: Boolean = false) {
    fun toBundle() = Bundle().apply {
        putBoolean(C.OK, ok)
        message?.let { putString(C.MESSAGE, it) }
        putBoolean(C.REFRESH, refresh)
    }
}

/** App side of the Settings add-on: same setting objects and side effects as the Compose pages. */
internal object SettingsAddonPages {
    private const val TAG = "SettingsAddon"
    private const val SYSTEMUI = "com.android.systemui"
    private const val LAUNCHER = "com.android.launcher"

    // Keys: <namespace>.<name>
    private const val CC = "cc."
    private const val CORE = "corepatch."
    private const val BADGE = "badge."
    private const val NP = "np."
    private const val ENABLED = "enabled."
    private const val QS_CORNER = "qscorner."
    private const val QS_PCT = "qspct."
    private const val SIDE_PCT = "sidepct."
    private const val RECENT_RADIUS = "recent.radius"
    private const val GRID_COLUMNS = "grid.columns"
    private const val GRID_ROWS = "grid.rows"
    private const val SEARCH_WIDTH = "searchwidth."
    private const val DOCK_MODE = "dock.mode"
    private const val DOCK_RADIUS = "dock.radius"
    private const val TOP_WIDTH = "launcher.top_width"
    private const val NAV_LENGTH = "nav.length"
    private const val SPEED = "speed."
    private const val BACK = "back."
    private const val POWER = "power."
    private const val CUSTOM_NUMBER = "custom."
    private const val IOS = "iosmotion."
    private const val KP = "kp."
    private const val LFEAT = "lfeat."
    private const val APPEARANCE = "appearance."
    private const val SB_LAYOUT = "sblayout."
    private const val MONET = "systemui.monet"
    private const val APPS = "apps."
    private const val COUI_DIVIDERS = "coui.dividers"
    private const val APP_ERROR_PAGE = "apperror:"
    private const val APP_ERRORS_ENABLED = "apperrors.enabled"
    private const val APP_ERRORS_KIND = "apperrors.kind"
    private const val ACTION_APP_ERRORS_CLEAR = "apperrors.clear"
    private const val ACTION_APP_ERROR_COPY = "apperror.copy:"
    private const val PUSH_FILTER = "push.filter"
    private const val TOUCH_OVERRIDE = "touch.override"
    private const val TOUCH_AUTO_START = "touch.autostart"
    private const val ACTION_TOUCH_PRESET = "touch.preset:"
    private const val ACTION_TOUCH_RESTORE = "touch.restore"
    private const val ACTION_TOUCH_REFRESH = "touch.refresh"
    private const val ACTION_TOUCH_COPY = "touch.copy"
    private const val SB_ORDER = "sborder."
    private const val SB_SIM_ORDER = "sbsimorder."
    private const val SB_SIM_ENABLED = "sbsimorder.enabled"
    private const val ACTION_SB_ORDER_RESET = "sborder.reset"
    private const val ACTION_ESIM_REFRESH = "esimdiag.refresh"
    private const val NB_TYPE = "nb.type."
    private const val NB_APP = "nb.app."
    private const val OTA_ART_PICK = "otaart.pick"
    private const val OTA_ART_CROP = "otaart.crop"
    private const val ACTION_OTA_ART_RESTORE = "otaart.restore"
    private const val ACTION_NB_SELECT = "nb.select"
    private const val ACTION_NB_ENABLE = "nb.enable"
    private const val ACTION_NB_DISABLE = "nb.disable"
    private const val ACTION_NB_UNDO = "nb.undo"
    private const val ACTION_NB_REFRESH = "nb.refresh"
    private const val ACTION_PUSH_REFRESH = "push.refresh"
    private const val GLASS_ON = "glass.enabled"
    private const val GLASS = "glass."
    private const val GLASS_SCENE = "glassscene."
    private const val LG_SURFACE = "lg.surface"
    private const val APPS_ENABLED = "appsenabled."
    private const val NOTI_REMOVE = "notiremove."
    private const val CARRIER_ENABLED = "carrier.enabled"
    private const val CARRIER_NAME = "carrier.name."
    private const val ACTION_CARRIER_RESET = "carrier.reset"
    private const val ASSISTANT = "launcher.assistant_screen"
    private const val DENSITY = "density.enabled"
    private const val DENSITY_DPI = "density.dpi"
    private const val DENSITY_KEEP = "density.keep"
    private const val GESTURE = "lgesture."
    private const val GRID_ENABLED = "grid.enabled"
    private const val SEARCH_MODE = "search.mode"
    private const val SEARCH_COMPAT = "search.compat"
    private const val WIDGET_LABELS = "launcher.widget_labels"
    private const val INDICATOR_TAP = "launcher.indicator_tap"
    private const val SPACING_OFFSET = "lgesture_offset.spacing"
    private const val WALLPAPER_MOTION = "wallpaper.motion"
    private const val AOSP_VOLUME = "aospvolume.scale"
    private const val SB_MARGIN = "sbmargin."
    private const val ACCOUNT_PERCENT = "settings.account_percent"
    private const val AOD_DARK = "aod.dark"
    private const val AOD_BRIGHT = "aod.bright"
    private const val AOD_MULTIPLIER = "aod.multiplier"
    private const val NAV_OPACITY = "nav.opacity"
    private const val NAV_GEOMETRY = "nav.geometry."
    private const val CC_ENABLED = "cc.enabled"
    private const val CC_TILE_NAMES = "cc.tile_names"
    private const val CC_FOLDER_SIZE = "cc.folder_size"
    private const val CC_LOCK_ACTIONS = "cc.lock_actions"
    private const val CC_RAIL = "cc.rail"
    private const val CC_RAIL_ICON = "cc.rail_icon."
    private const val NP_ENABLED = "np.enabled"
    private const val NP_MODE = "np.mode"
    private const val NP_SHOW = "np.show"
    private const val ACTION_SCOPE = "scope:"
    private const val ACTION_SCOPE_REBOOT = "scopereboot:"
    private const val ACTION_NP_TEST = "np.test"
    private const val ACTION_NP_FIX = "np.fix"

    private val npBooleans = mapOf(
        Prefs.KEY_SIDE_LEFT to false, Prefs.KEY_AUTO_TONE to true, Prefs.KEY_STACK to true,
        Prefs.KEY_HIDE_ONGOING to false, Prefs.KEY_SYS_BLUR to false, Prefs.KEY_PANEL_SHOT to true,
    )
    private data class NpSlider(val key: String, val title: Int, val sub: Int?, val min: Int, val max: Int, val unit: String)
    private val sidebarSliders = listOf(
        NpSlider(Prefs.KEY_OPACITY, R.string.np_opacity, null, 50, 100, "%"),
        NpSlider(Prefs.KEY_BAR_POS, R.string.np_position, R.string.np_position_sub, 5, 95, "%"),
        NpSlider(Prefs.KEY_BAR_LEN, R.string.np_length, R.string.np_length_sub, 3, 30, "%"),
        NpSlider(Prefs.KEY_BAR_W, R.string.np_thickness, null, 2, 14, "dp"),
    )
    private val blurSliders = listOf(
        NpSlider(Prefs.KEY_CARD, R.string.np_card_dark, R.string.np_card_dark_sub, 0, 100, "%"),
        NpSlider(Prefs.KEY_BLUR, R.string.np_panel_blur, null, 0, 150, ""),
        NpSlider(Prefs.KEY_CLEAR, R.string.np_panel_clear, R.string.np_panel_clear_sub, 0, 100, "%"),
    )
    private val npSliders = (sidebarSliders + blurSliders).associateBy { it.key }

    fun title(context: Context, page: String): String = enabledGroup(page)?.let { featurePageTitle(context, it) } ?: context.getString(when {
        page.startsWith(APP_ERROR_PAGE) -> R.string.app_errors_detail
        else -> when (page) {
        C.PAGE_CONTROL_CENTRE -> R.string.feature_group_control_center
        C.PAGE_CORE_PATCH -> R.string.corepatch_title
        C.PAGE_BADGES -> R.string.launcher_group_badges
        C.PAGE_NOTI_PANEL -> R.string.np_app_name
        else -> R.string.app_name
    } })

    fun rows(context: Context, page: String): List<SettingsAddonRow>? = when (page) {
        C.PAGE_MAIN -> main(context)
        C.PAGE_CONTROL_CENTRE -> controlCentre(context)
        C.PAGE_CORE_PATCH -> corePatch(context)
        C.PAGE_BADGES -> badges(context)
        C.PAGE_NOTI_PANEL -> notiPanel(context)
        else -> page.takeIf { it.startsWith(APP_ERROR_PAGE) }?.removePrefix(APP_ERROR_PAGE)?.toLongOrNull()
            ?.let { appErrorDetail(context, it) } ?: enabledGroup(page)?.let { featurePage(context, it) }
    }

    fun pageBundle(context: Context, page: String): Bundle? {
        val rows = rows(context, page) ?: return null
        return Bundle().apply {
            putString(C.TITLE, title(context, page))
            putParcelableArrayList(C.ROWS, ArrayList(rows.map { toBundle(it) }))
            scopeMode(page)?.let { mode -> scope(context, mode)?.let { message ->
                // The page's scope (restart) button, like the refresh button on the app's feature pages.
                putString(C.SCOPE, ACTION_SCOPE + mode.name)
                putString(C.SCOPE_REBOOT, ACTION_SCOPE_REBOOT + mode.name)
                putString(C.SCOPE_REBOOT_LABEL, context.getString(R.string.feature_restart_system_option))
                putString(C.SCOPE_TITLE, context.getString(R.string.feature_restart_scope_confirm_title))
                putString(C.SCOPE_LABEL, context.getString(R.string.feature_restart_scope_confirm_action))
                putString(C.SCOPE_MESSAGE, message)
            } }
        }
    }

    fun toBundle(row: SettingsAddonRow): Bundle = Bundle().apply {
        when (row) {
            is SettingsAddonRow.Category -> {
                putString(C.TYPE, C.TYPE_CATEGORY); putString(C.TITLE, row.title)
                if (row.compact) putBoolean(C.COMPACT, true)
            }
            is SettingsAddonRow.Switch -> {
                putString(C.TYPE, C.TYPE_SWITCH); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); putBoolean(C.VALUE, row.checked); putBoolean(C.ENABLED, row.enabled)
                if (row.icons.isNotEmpty()) putStringArray(C.ICONS, row.icons.toTypedArray())
            }
            is SettingsAddonRow.Input -> {
                putString(C.TYPE, C.TYPE_INPUT); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); putString(C.VALUE, row.value); putString(C.HINT, row.hint)
            }
            is SettingsAddonRow.Color -> {
                putString(C.TYPE, C.TYPE_COLOR); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); putString(C.VALUE, row.value)
                putStringArray(C.LABELS, row.choices.map { it.first }.toTypedArray())
                putStringArray(C.VALUES, row.choices.map { it.second }.toTypedArray())
            }
            is SettingsAddonRow.Choice -> {
                putString(C.TYPE, C.TYPE_CHOICE); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); putStringArray(C.LABELS, row.labels.toTypedArray())
                putStringArray(C.VALUES, row.values.toTypedArray()); putString(C.VALUE, row.selected)
            }
            is SettingsAddonRow.Slider -> {
                putString(C.TYPE, C.TYPE_SLIDER); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); putInt(C.MIN, row.min); putInt(C.MAX, row.max); putInt(C.VALUE, row.value)
                putString(C.UNIT, row.unit); putInt(C.DEFAULT, row.default); putBoolean(C.ENABLED, row.enabled)
                putInt(C.STEP, row.step); putInt(C.DIVISOR, row.divisor); putBoolean(C.TRIM, row.trim)
                row.reset?.let { putInt(C.RESET, it) }
                row.labels?.let { putStringArray(C.VALUE_LABELS, it.toTypedArray()) }
                row.format?.let { putString(C.FORMAT, it) }
                row.special?.let { (value, label) -> putInt(C.SPECIAL_VALUE, value); putString(C.SPECIAL_LABEL, label) }
            }
            is SettingsAddonRow.Page -> {
                putString(C.TYPE, C.TYPE_PAGE); putString(C.TARGET, row.target); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary)
                if (row.icons.isNotEmpty()) putStringArray(C.ICONS, row.icons.toTypedArray())
            }
            is SettingsAddonRow.Link -> {
                putString(C.TYPE, C.TYPE_LINK); putString(C.TITLE, row.title); putString(C.SUMMARY, row.summary)
                putParcelable(C.INTENT, row.intent)
            }
            is SettingsAddonRow.Action -> {
                putString(C.TYPE, C.TYPE_ACTION); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); row.confirm?.let { putString(C.CONFIRM, it) }
            }
            is SettingsAddonRow.Artwork -> {
                putString(C.TYPE, C.TYPE_ARTWORK); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putBoolean(C.ARTWORK_PICK, row.pick); row.image?.let { putString(C.IMAGE_URI, it) }
                putFloat(C.CROP_X, row.crop.x); putFloat(C.CROP_Y, row.crop.y); putFloat(C.CROP_ZOOM, row.crop.zoom)
                putBoolean(C.ARTWORK_CLASSIC, row.classic); putString(C.MESSAGE, row.error)
                putString(C.DIALOG_TITLE, row.dialogTitle); putString(C.DIALOG_MESSAGE, row.help)
            }
            is SettingsAddonRow.Info -> {
                putString(C.TYPE, C.TYPE_INFO); putString(C.TITLE, row.title); putString(C.SUMMARY, row.summary)
                if (row.icons.isNotEmpty()) putStringArray(C.ICONS, row.icons.toTypedArray())
            }
        }
    }

    // ---------- pages ----------

    private fun enabledGroup(page: String): FeaturePageMode? = page.takeIf { it.startsWith(C.PAGE_ENABLED_PREFIX) }
        ?.removePrefix(C.PAGE_ENABLED_PREFIX)?.let { name -> FeaturePageMode.entries.firstOrNull { it.name == name } }

    /** Dedicated add-on pages and the app feature page each one stands for. */
    private val pilotModes = linkedMapOf(
        FeaturePageMode.SystemUiControlCenter to C.PAGE_CONTROL_CENTRE,
        FeaturePageMode.CorePatch to C.PAGE_CORE_PATCH,
        FeaturePageMode.DesktopIcons to C.PAGE_BADGES,
        FeaturePageMode.NotiPanel to C.PAGE_NOTI_PANEL,
    )

    private fun scopeMode(page: String): FeaturePageMode? =
        enabledGroup(page) ?: pilotModes.entries.firstOrNull { it.value == page }?.key

    /** Features 리노 has turned on, by app feature page (the same split as the app's pages). */
    private fun activePages(context: Context): Map<FeaturePageMode, List<EnabledFeatureCatalog.Entry>> =
        runBlocking { EnabledFeatureCatalog.read(context) }.groupBy { it.page }.toSortedMap(compareBy { it.ordinal })

    /**
     * Section per target app (시스템 UI, 시스템 런처, 안드로이드 시스템 …), and under it each app feature page that
     * has something turned on. A page opens with all of its options, not only the ones that are on.
     */
    /**
     * Same as the app's 기능 screen: its grid entries in order (with the same app icons) as a list, then the
     * COUI / 도구 / 더보기 rows. Each opens the same page the app opens.
     */
    private fun main(context: Context): List<SettingsAddonRow> {
        val version = SystemAdaptationVersion.ColorOs17
        val (entries, auxiliary) = featureNavMain()
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Category(context.getString(R.string.tab_features)))
        rows += entries.map { navRow(context, it) }
        if (auxiliary.isNotEmpty()) {
            rows += SettingsAddonRow.Category("", compact = true)
            rows += auxiliary.map { SettingsAddonRow.Page(C.PAGE_ENABLED_PREFIX + it.name, featurePageTitle(context, it), "") }
        }
        AppLogStore.i(TAG, "Add-on main: ${entries.size} pages + ${auxiliary.map { it.name }}")
        return rows + mainModule(context)
    }

    private fun navRow(context: Context, entry: FeatureNavEntry): SettingsAddonRow.Page {
        // The app titles the installer entry by what is installed; featurePageTitle does the same.
        val title = if (entry.page == FeaturePageMode.AppInstaller) featurePageTitle(context, entry.page) else context.getString(entry.title)
        return SettingsAddonRow.Page(C.PAGE_ENABLED_PREFIX + entry.page.name, title,
            if (entry.summary == 0) "" else context.getString(entry.summary),
            entry.iconPackages.ifEmpty { if (entry.summary == 0) listOf(C.MODULE_ICON) else emptyList() })
    }

    /**
     * Pages laid out exactly like the app screen: same sections (titles, order), same rows and the same rows hidden
     * until their switch is on. Null for pages that still use the generic option list.
     */
    private fun structured(context: Context, mode: FeaturePageMode, version: SystemAdaptationVersion): List<SettingsAddonRow>? {
        val oxygen15 = false // ColorOS 17 only since the 12-16 upstream sync
        return when (mode) {
            FeaturePageMode.DesktopLayout -> desktopLayout(context, mode, oxygen15)
            FeaturePageMode.DesktopIcons -> desktopIcons(context, mode, oxygen15)
            FeaturePageMode.DesktopRecent -> desktopRecent(context, mode)
            FeaturePageMode.DesktopPages -> desktopPages(context, mode, oxygen15)
            FeaturePageMode.SystemUiNative -> page(context, mode) {
                entry(R.string.feature_native_notify_icon_title, R.string.feature_native_notify_icon_summary)
                entry(R.string.feature_native_power_menu_title, R.string.feature_native_power_menu_summary)
                if (entry(R.string.feature_aosp_volume_title, R.string.feature_aosp_volume_summary)) {
                    add(aospVolume(context))
                    entry(R.string.feature_aosp_volume_hide_in_qs, R.string.feature_aosp_volume_hide_in_qs_summary)
                }
                entry(R.string.native_live_update_title, R.string.native_live_update_summary)
                entry(R.string.feature_c16_stacked_signal_title, R.string.feature_c16_stacked_signal_summary)
                entry(R.string.feature_force_native_clipboard_overlay_title, R.string.feature_force_native_clipboard_overlay_summary)
                card()
                entry(R.string.aosp_ui_charging_effect_title)
                entry(R.string.aosp_ui_charging_sound_title)
            }
            FeaturePageMode.SystemUiVolume -> page(context, mode) {
                section(R.string.custom_volume_steps)
                add(customRows(context, Custom.Feature.VolumeSteps)); used += systemCustomizationDefinition(Custom.Feature.VolumeSteps).title
                section(R.string.side_volume_group)
                if (entry(R.string.side_volume_percentage_title, R.string.side_volume_percentage_summary))
                    sub(FeaturePageMode.SystemUiSideVolumePercentageSettings, R.string.qs_slider_percentage_properties)
                entry(R.string.side_volume_keep_wide_title)
                section(R.string.volume_group_alerts)
                entry(R.string.volume_block_hearing_safety_warning_title, R.string.volume_block_hearing_safety_warning_summary)
            }
            FeaturePageMode.SystemUiSideVolumePercentageSettings -> percentage(context, SIDE_PCT).filter { it !is SettingsAddonRow.Category }
            FeaturePageMode.SystemUiPercentageSettings -> percentage(context, QS_PCT).filter { it !is SettingsAddonRow.Category }
            FeaturePageMode.SystemUiCornerSettings -> qsCorners(context)
            FeaturePageMode.SystemUiDynamicColor -> page(context, mode) {
                val specs = listOf(LspConfig.SYSTEMUI_MONET_COLOR_SPEC_2025 to "SPEC_2025", LspConfig.SYSTEMUI_MONET_COLOR_SPEC_2021 to "SPEC_2021",
                    LspConfig.SYSTEMUI_MONET_COLOR_SPEC_OFF to s(R.string.feature_monet_color_spec_off))
                used += R.string.feature_monet_color_spec_title
                rows += SettingsAddonRow.Choice(MONET, s(R.string.feature_monet_color_spec_title), s(R.string.feature_monet_color_spec_summary),
                    specs.map { it.second }, specs.map { it.first.toString() }, LspConfig.getSystemUiMonetColorSpecMode(context).toString())
                entry(R.string.feature_force_tonal_spot_title, R.string.feature_force_tonal_spot_summary)
            }
            FeaturePageMode.SystemUiClock -> page(context, mode) {
                entry(R.string.clock_lock_seconds)
                if (entry(R.string.clock_period_title)) {
                    entry(R.string.clock_period_format); entry(R.string.clock_period_small); entry(R.string.clock_period_shade)
                }
                entry(R.string.clock_compact_spacing)
                entry(R.string.clock_tabular_digits)
            }
            FeaturePageMode.SystemUiStatusBarLayout -> page(context, mode) {
                val state = StatusBarLayoutSettings.state(context)
                section(R.string.statusbar_arrangement_group)
                switch(SB_LAYOUT + "order", R.string.statusbar_order_title, state.orderEnabled)
                if (state.orderEnabled) sub(FeaturePageMode.SystemUiIconOrder, R.string.statusbar_order_settings_title)
                switch(APPEARANCE + SystemUiAppearance.Mirror.name, SystemUiAppearance.Mirror.title, SystemUiAppearance.Mirror.read(context) != 0)
                appearance(this, statusBar = true)
            }
            FeaturePageMode.SystemUiStatusBarNetwork -> page(context, mode) {
                section(R.string.carrier_name_group)
                carrierName(this)
                section(R.string.feature_large_network_type_title)
                if (entry(R.string.feature_large_network_type_title, R.string.feature_large_network_type_summary)) {
                    entry(R.string.feature_large_network_position_title)
                    entry(R.string.feature_large_network_artwork_title, R.string.feature_large_network_artwork_summary)
                    entry(R.string.feature_large_network_lte_title, R.string.feature_large_network_lte_summary)
                    entry(R.string.feature_large_network_font_title, R.string.feature_large_network_font_summary)
                    entry(R.string.feature_large_network_bold_title, R.string.feature_large_network_bold_summary)
                }
                section(R.string.status_bar_group_network)
                if (entry(R.string.feature_only_data_sim_signal_title, R.string.feature_only_data_sim_signal_summary))
                    entryIfListed(R.string.feature_only_data_sim_independent_title)
                if (!oxygen15) entry(R.string.feature_international_network_display_title, R.string.feature_international_network_display_summary)
                entry(R.string.feature_hide_mobile_roaming_indicator_title, R.string.feature_hide_mobile_roaming_indicator_summary)
                entry(R.string.feature_hide_network_activity_indicator_title, R.string.feature_hide_network_activity_indicator_summary)
                entry(R.string.feature_hide_disconnected_bluetooth_title, R.string.feature_hide_disconnected_bluetooth_summary)
            }
            FeaturePageMode.SystemUiStatusBarBattery -> page(context, mode) {
                entry(R.string.feature_fluid_cloud_battery_title, R.string.feature_fluid_cloud_battery_summary)
            }
            FeaturePageMode.SystemUiStatusBarInteraction -> page(context, mode) {
                entryIfListed(R.string.feature_status_bar_double_tap_to_top_title, R.string.feature_status_bar_double_tap_to_top_summary)
                entryIfListed(R.string.feature_status_bar_remove_to_top_whitelist_title, R.string.feature_status_bar_remove_to_top_whitelist_summary)
                rest()
                if (!oxygen15) entry(R.string.status_bar_keep_title, R.string.status_bar_keep_summary)
            }
            FeaturePageMode.SystemUiNotificationCenter -> page(context, mode) {
                appearance(this, statusBar = false)
                section(R.string.custom_group_notification_display)
                if (!oxygen15) entry(R.string.feature_international_notification_style_title, R.string.feature_international_notification_style_summary)
                entry(R.string.retain_lockscreen_notifications_title, R.string.retain_lockscreen_notifications_summary)
                section(R.string.custom_group_notification_clear)
                add(customRows(context, Custom.Feature.NotificationClearSize)); used += systemCustomizationDefinition(Custom.Feature.NotificationClearSize).title
                entry(R.string.feature_round_notification_clear_button_title, R.string.feature_round_notification_clear_button_summary)
                entry(R.string.hide_notification_clear_title, R.string.hide_notification_clear_summary)
                section(R.string.notification_removal_title)
                rows += SettingsAddonRow.Page(C.PAGE_ENABLED_PREFIX + FeaturePageMode.NotificationRemoval.name, s(R.string.notification_removal_title),
                    s(R.string.notification_removal_entry_summary))
            }
            FeaturePageMode.SystemUiSmallWindow -> page(context, mode) {
                listOf(R.string.small_window_group_behavior to listOf(R.string.small_window_hide_recents to R.string.small_window_hide_recents_summary,
                        R.string.small_window_mute_stashed to R.string.small_window_mute_stashed_summary),
                    R.string.small_window_group_performance to listOf(R.string.small_window_unlimited_count to R.string.small_window_unlimited_count_summary,
                        R.string.small_window_unlimited_frame_rate to R.string.small_window_unlimited_frame_rate_summary,
                        R.string.small_window_keep_running to R.string.small_window_keep_running_summary),
                    R.string.small_window_group_edge to listOf(R.string.small_window_white_bar to R.string.small_window_white_bar_summary,
                        R.string.small_window_safe_inset to R.string.small_window_safe_inset_summary),
                    R.string.small_window_group_layout to listOf(R.string.small_window_landscape_ratio to R.string.small_window_landscape_ratio_summary,
                        R.string.small_window_larger_size to R.string.small_window_larger_size_summary,
                        R.string.small_window_compact_caption to R.string.small_window_compact_caption_summary),
                ).forEach { (group, options) ->
                    // The app drops options the system lacks; the catalog lists the same ones.
                    val shown = options.filter { it.first in entries.rows }
                    if (shown.isEmpty()) return@forEach
                    section(group)
                    shown.forEach { (title, summary) -> entry(title, summary) }
                }
            }
            FeaturePageMode.SystemUiLockScreen -> page(context, mode) {
                section(R.string.keyguard_display_group)
                entry(R.string.keyguard_face_capsule_title, R.string.keyguard_face_capsule_summary)
                entry(R.string.keyguard_gesture_handle_title)
                section(R.string.keyguard_fingerprint_group)
                if (entry(R.string.keyguard_face_tap_title, R.string.keyguard_face_tap_summary))
                    entry(R.string.keyguard_face_tap_animation_title, R.string.keyguard_face_tap_animation_summary)
                if (!oxygen15) {
                    section(R.string.keyguard_password_group)
                    entry(R.string.keyguard_shuffle_pin_title, R.string.keyguard_shuffle_pin_summary)
                    entry(R.string.keyguard_swipe_pin_title, R.string.keyguard_swipe_pin_summary)
                    entry(R.string.keyguard_block_password_highlight_title, R.string.keyguard_block_password_highlight_summary)
                    entry(R.string.keyguard_hide_emergency_title, R.string.keyguard_hide_emergency_summary)
                }
            }
            FeaturePageMode.SystemUiNavigationBar -> page(context, mode) {
                entry(R.string.rotation_suggestion_hide_title, R.string.rotation_suggestion_hide_summary)
                if (entry(R.string.feature_navigation_handle_length_title)) add(navigationHandle(context))
                entry(R.string.feature_immersive_navigation_title, R.string.feature_immersive_navigation_summary)
                entry(R.string.feature_navigation_handle_auto_hide_title, R.string.feature_navigation_handle_auto_hide_summary)
            }
            FeaturePageMode.SystemUiFluidCloud -> page(context, mode) {
                if (!oxygen15) {
                    section(R.string.feature_fluid_cloud_card_group)
                    entry(R.string.feature_fluid_cloud_material_title)
                }
                section(R.string.fluid_media_group)
                if (entry(R.string.fluid_media_blacklist_title, R.string.fluid_media_blacklist_summary))
                    sub(FeaturePageMode.SystemUiFluidCloudMediaBlacklist, R.string.fluid_media_apps_title)
                if (!oxygen15) {
                    section(R.string.fluid_browser_group)
                    entry(R.string.fluid_browser_title, R.string.fluid_browser_summary)
                    section(R.string.fluid_recents_group)
                    entry(R.string.fluid_recents_title, R.string.fluid_recents_summary)
                }
            }
            FeaturePageMode.SettingsAppearance -> page(context, mode) {
                section(R.string.settings_home_cleanup_group)
                entry(R.string.settings_home_hide_account_title, R.string.settings_home_hide_account_summary)
                entry(R.string.settings_home_hide_guide_title, R.string.settings_home_hide_guide_summary)
                entry(R.string.settings_home_hide_update_title, R.string.settings_home_hide_update_summary)
                section(R.string.settings_account_size_group)
                if (entry(R.string.settings_account_size_title, R.string.settings_account_size_summary)) add(accountSize(context))
                if (!oxygen15) {
                    section(R.string.feature_group_settings_interface)
                    entry(R.string.feature_settings_title_collapsed_title, R.string.feature_settings_title_collapsed_summary)
                    entry(R.string.settings_title_lock_title, R.string.settings_title_lock_summary)
                }
                section(R.string.display_enhancement_group)
                entry(R.string.display_enhancement_sr_thermal_title)
                entry(R.string.display_enhancement_color_thermal_title)
                if (!oxygen15) {
                    section(R.string.feature_group_screen_refresh_rate)
                    entry(R.string.feature_settings_unlock_refresh_rate_title, R.string.feature_settings_unlock_refresh_rate_summary)
                    entry(R.string.feature_refresh_165_unlock_title, R.string.feature_refresh_165_unlock_summary)
                    entry(R.string.feature_settings_force_global_extreme_refresh_rate_title, R.string.feature_settings_force_global_extreme_refresh_rate_summary)
                    entry(R.string.feature_settings_disable_adaptive_refresh_rate_title, R.string.feature_settings_disable_adaptive_refresh_rate_summary)
                }
            }
            FeaturePageMode.SettingsApps -> page(context, mode) {
                section(R.string.feature_group_app_management)
                entry(R.string.feature_settings_app_info_card_title, R.string.feature_settings_app_info_card_summary)
                entry(R.string.feature_settings_restore_app_open_button_title, R.string.feature_settings_restore_app_open_button_summary)
            }
            FeaturePageMode.SettingsPermissions -> page(context, mode) {
                section(R.string.feature_group_developer_options)
                entry(R.string.feature_permission_monitor_title, R.string.feature_permission_monitor_summary)
                section(R.string.feature_group_special_permissions)
                entry(R.string.feature_settings_skip_special_permission_risk_confirm_title, R.string.feature_settings_skip_special_permission_risk_confirm_summary)
            }
            FeaturePageMode.SettingsAboutDevice -> page(context, mode) {
                // The app's OtaArtworkSettings card: 이미지 선택, (saved image) 자르기 / 복원, 정보 숨기기.
                section(R.string.ota_art_section)
                rows += otaArtwork(context)
                entry(R.string.ota_art_hide)
                section(R.string.feature_group_about_device)
                entry(R.string.feature_settings_c15_about_layout_title, R.string.feature_settings_c15_about_layout_summary)
            }
            FeaturePageMode.SettingsRegion -> page(context, mode) {
                entry(R.string.feature_settings_force_google_title, R.string.feature_settings_force_google_summary)
                entry(R.string.feature_settings_international_title, R.string.feature_settings_international_summary)
                entry(R.string.feature_settings_force_app_auto_start_title, R.string.feature_settings_force_app_auto_start_summary)
                entry(R.string.feature_settings_international_wallet_title, R.string.feature_settings_international_wallet_summary)
                entry(R.string.feature_settings_restore_domestic_about_device_title, R.string.feature_settings_restore_domestic_about_device_summary)
                entry(R.string.feature_settings_restore_smart_lock_title, R.string.feature_settings_restore_smart_lock_summary)
                entry(R.string.feature_settings_restore_domestic_auxiliary_functions_title, R.string.feature_settings_restore_domestic_auxiliary_functions_summary)
            }
            FeaturePageMode.AndroidSystem -> page(context, mode) {
                displayDensity(this)
                if (!oxygen15) {
                    section(R.string.feature_group_google_services)
                    entry(R.string.feature_settings_gms_region_bypass_title, R.string.feature_settings_gms_region_bypass_summary)
                }
                section(R.string.feature_group_system_root)
                entry(R.string.feature_system_root_detection_title, R.string.feature_system_root_detection_summary)
                section(R.string.feature_screen_capture_group)
                entry(R.string.feature_screen_capture_title, R.string.feature_screen_capture_summary)
                if (!oxygen15 && SideKeyFeaturePolicy.available) {
                    section(R.string.side_key_group)
                    sub(FeaturePageMode.SideKey, R.string.side_key_title, R.string.side_key_entry_summary)
                }
            }
            FeaturePageMode.Coui -> couiPage(context, version)
            FeaturePageMode.AppErrors -> appErrors(context)
            FeaturePageMode.SystemMessages -> pushMonitor(context)
            FeaturePageMode.TouchSampling -> touchSampling(context)
            FeaturePageMode.SystemUiIconOrder -> iconOrder(context)
            FeaturePageMode.EsimDiagnostics -> esimDiagnostics(context)
            FeaturePageMode.NotificationBatch -> notificationBatch(context)
            FeaturePageMode.SoftLightGlass -> softLightGlass(context)
            FeaturePageMode.LiquidGlass -> liquidGlass(context)
            FeaturePageMode.DesktopHiddenApps -> appPicker(context, HIDDEN_APPS)
            FeaturePageMode.SystemUiFluidCloudMediaBlacklist -> appPicker(context, FLUID_APPS)
            FeaturePageMode.NotificationRemoval -> page(context, mode) {
                listOf(LspConfig.NotificationRemovalFeature.Overlay to R.string.notification_removal_overlay,
                    LspConfig.NotificationRemovalFeature.Vpn to R.string.notification_removal_vpn,
                    LspConfig.NotificationRemovalFeature.DeveloperMode to R.string.notification_removal_developer,
                    LspConfig.NotificationRemovalFeature.ExtremeRefreshRate to R.string.notification_removal_extreme_refresh_rate,
                    LspConfig.NotificationRemovalFeature.ChargingCompleted to R.string.notification_removal_charging,
                    LspConfig.NotificationRemovalFeature.Flashlight to R.string.notification_removal_flashlight,
                    LspConfig.NotificationRemovalFeature.HighBatteryConsumption to R.string.notification_removal_consumption,
                    LspConfig.NotificationRemovalFeature.HighPerformance to R.string.notification_removal_performance,
                    LspConfig.NotificationRemovalFeature.DoNotDisturb to R.string.notification_removal_dnd,
                    LspConfig.NotificationRemovalFeature.HotspotPowerConsumption to R.string.notification_removal_hotspot,
                    LspConfig.NotificationRemovalFeature.MuteNotifications to R.string.notification_removal_mute,
                    LspConfig.NotificationRemovalFeature.GtMode to R.string.notification_removal_gt,
                )
                    .forEach { (feature, title) ->
                        switch(NOTI_REMOVE + feature.name, title, LspConfig.isNotificationRemovalEnabled(context, feature))
                    }
            }
            FeaturePageMode.SystemUiControlCenter -> page(context, mode) {
                section(R.string.qs_tile_corner_group)
                if (entry(R.string.qs_tile_corner_title, R.string.qs_tile_corner_summary))
                    sub(FeaturePageMode.SystemUiCornerSettings, R.string.qs_tile_corner_settings_title)
                if (entry(R.string.qs_slider_percentage_title, R.string.qs_slider_percentage_summary))
                    sub(FeaturePageMode.SystemUiPercentageSettings, R.string.qs_slider_percentage_properties)
                card()
                add(controlCentre(context)); used += R.string.control_centre_grid_title
                section(R.string.control_center_group_visibility)
                entry(R.string.feature_hide_qs_edit_title, R.string.feature_hide_qs_edit_summary)
                entry(R.string.feature_hide_qs_settings_title, R.string.feature_hide_qs_settings_summary)
                entry(R.string.feature_hide_qs_top_carrier_title, R.string.feature_hide_qs_top_carrier_summary)
                entry(R.string.feature_hide_qs_more_title, R.string.feature_hide_qs_more_summary)
            }
            else -> SettingsAddonLayouts.pages[mode]?.let { layout -> layoutPage(context, mode, layout) }
        }
    }

    /** Pages read from the app's Compose layout: its headings, and its rows in order, for the rows the catalog lists. */
    private fun layoutPage(context: Context, mode: FeaturePageMode, layout: List<SettingsAddonLayouts.Item>) = page(context, mode) {
        var heading: Int? = null
        layout.forEach { item ->
            when (item) {
                is SettingsAddonLayouts.Section -> heading = item.title
                is SettingsAddonLayouts.Row -> if (item.title in entries.rows && item.title !in used) {
                    heading?.let { section(it) }
                    heading = null
                    entry(item.title, item.summary)
                }
            }
        }
    }

    /**
     * Builds one page in the app's order. [entry] shows the catalog row (switch, or a link when only the app can
     * edit it) with the app's summary; rows the catalog doesn't list open the app. Catalog rows the layout doesn't
     * name are added at the end, so nothing the app shows goes missing.
     */
    private class PageBuilder(val context: Context, val entries: PageEntries, val open: Intent) {
        val rows = mutableListOf<SettingsAddonRow>()
        val used = mutableSetOf<Int>()
        fun s(id: Int): String = context.getString(id)
        fun section(title: Int) { rows += SettingsAddonRow.Category(s(title)) }
        /** A new card without a heading, where the app starts a second group. */
        fun card() { rows += SettingsAddonRow.Category("") }
        fun add(list: List<SettingsAddonRow>) { rows += list.filter { it !is SettingsAddonRow.Category } }
        fun switch(key: String, title: Int, checked: Boolean, summary: Int = 0) {
            used += title
            rows += SettingsAddonRow.Switch(key, s(title), if (summary == 0) "" else s(summary), checked)
        }
        fun sub(mode: FeaturePageMode, title: Int, summary: Int = 0) {
            rows += SettingsAddonRow.Page(C.PAGE_ENABLED_PREFIX + mode.name, s(title), if (summary == 0) "" else s(summary))
        }
        /** Returns whether the row is on, for the rows the app only shows under it. */
        fun entry(title: Int, summary: Int = 0): Boolean {
            used += title
            val row = with(SettingsAddonPages) { entries.row(context, title, summary) }
                ?: SettingsAddonRow.Link(s(title), if (summary == 0) "" else s(summary), open)
            rows += row
            return (row as? SettingsAddonRow.Switch)?.checked ?: (row is SettingsAddonRow.Link && row.summary.startsWith(s(R.string.np_state_on)))
        }
        /** Like [entry], but only for rows that exist on this system (the catalog lists them). */
        fun entryIfListed(title: Int, summary: Int = 0) { if (title in entries.rows) entry(title, summary) }
        fun rest() { entries.rows.filterKeys { it !in used }.forEach { (title, row) -> used += title; rows += row } }
    }

    private fun page(context: Context, mode: FeaturePageMode, build: PageBuilder.() -> Unit): List<SettingsAddonRow> =
        PageBuilder(context, pageEntries(context, mode), appIntent(context)).apply { build(); rest() }.rows

    /** DisplayDensitySettingsGroup: switch (summary = current dpi), dpi slider and "keep" while it is on. */
    private fun displayDensity(builder: PageBuilder) = with(builder) {
        val state = runCatching { com.mi.onextbox.boot.DisplayDensity.read(context) }.getOrNull()
        section(R.string.display_density_title)
        used += R.string.display_density_title
        rows += SettingsAddonRow.Switch(DENSITY, s(R.string.display_density_title), state?.let { "${it.effective} dpi" }.orEmpty(),
            state?.enabled == true, state != null)
        if (state?.enabled != true) return@with
        // The reset icon restores the system density, like the app's reset (-1 here).
        rows += SettingsAddonRow.Slider(DENSITY_DPI, s(R.string.display_density_value), "", state.range.first, state.range.last,
            state.effective, " dpi", state.physical, reset = -1)
        rows += SettingsAddonRow.Switch(DENSITY_KEEP, s(R.string.display_density_keep), "", state.keep)
    }

    /** SystemUiAppearanceGroup: status bar icon geometry, or the notification corner options of the shade. */
    private fun appearance(builder: PageBuilder, statusBar: Boolean) = with(builder) {
        val options = if (statusBar) StatusBarIconLayout.options else listOf(SystemUiAppearance.HideSettings, SystemUiAppearance.Corners,
            SystemUiAppearance.Radius, SystemUiAppearance.Popup, SystemUiAppearance.Shade, SystemUiAppearance.Lock)
        val master = if (statusBar) SystemUiAppearance.Sides else SystemUiAppearance.Corners
        val on = master.read(context) == 1
        section(if (statusBar) R.string.statusbar_geometry_group else master.title)
        options.filter { it == master || it == SystemUiAppearance.HideSettings || on }.forEach { option ->
            val value = option.read(context)
            used += option.title
            rows += if (option.flag) SettingsAddonRow.Switch(APPEARANCE + option.name, s(option.title), "", value != 0)
            else when (option) {
                SystemUiAppearance.LeftScale, SystemUiAppearance.RightScale -> SettingsAddonRow.Slider(APPEARANCE + option.name,
                    s(option.title), "", option.range.first, option.range.last, value, "%", option.default)
                // Tenths of a dp, shown "18.0 dp" like the app.
                SystemUiAppearance.Radius -> SettingsAddonRow.Slider(APPEARANCE + option.name, s(option.title), "",
                    option.range.first, option.range.last, value, " dp", option.default, divisor = 10)
                else -> SettingsAddonRow.Slider(APPEARANCE + option.name, s(option.title), "", option.range.first, option.range.last,
                    value, " dp", option.default)
            }
        }
    }

    /** The catalog rows of one app page by title (one state read for the page), with the app's own summaries. */
    private class PageEntries(val rows: Map<Int, SettingsAddonRow>) {
        fun on(title: Int) = (rows[title] as? SettingsAddonRow.Switch)?.checked == true
    }

    private fun pageEntries(context: Context, mode: FeaturePageMode): PageEntries {
        val version = SystemAdaptationVersion.ColorOs17
        val entries = EnabledFeatureCatalog.entries.filter { it.page == mode }.distinctBy { it.title }
        if (entries.isEmpty()) return PageEntries(emptyMap())
        val configured = runBlocking { EnabledFeatureCatalog.configured(context, entries.mapTo(mutableSetOf()) { it.title }) }
        val actions = EnabledFeatureActions()
        return PageEntries(entries.associate { entry ->
            val on = EnabledFeatureCatalog.isActive(entry.title, configured)
            entry.title to entryRow(context, actions, entry, on, on || EnabledFeatureCatalog.dependenciesActive(entry.title, configured))
        })
    }

    /** A catalog row with the summary the app shows under it (the catalog row shows the feature's state instead). */
    private fun PageEntries.row(context: Context, title: Int, summary: Int = 0): SettingsAddonRow? {
        val text = if (summary == 0) "" else context.getString(summary)
        return when (val row = rows[title]) {
            is SettingsAddonRow.Switch -> row.copy(summary = text)
            is SettingsAddonRow.Link -> row.copy(summary = listOf(row.summary.substringBefore(" · "), text).filter { it.isNotBlank() }.joinToString(" · "))
            else -> null
        }
    }

    /** LauncherFeatureRows: one switch per item; a child row only shows while its parent is on. */
    private fun launcherFeatures(context: Context, items: List<com.mi.onextbox.ui.screens.LauncherFeatureItem>): List<SettingsAddonRow> {
        val states = items.associate { it.feature to LspConfig.isLauncherFeatureEnabled(context, it.feature) }
        return items.filter { item -> item.parent == null || (states[item.parent] ?: LspConfig.isLauncherFeatureEnabled(context, item.parent)) }
            .map { item -> SettingsAddonRow.Switch(LFEAT + item.feature.name, context.getString(item.title),
                if (item.summary != 0) context.getString(item.summary) else "", states.getValue(item.feature)) }
    }

    /** DesktopFeaturesPage, 홈 화면 레이아웃. */
    private fun desktopLayout(context: Context, mode: FeaturePageMode, oxygen15: Boolean): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        val e = pageEntries(context, mode)
        val grid = LauncherGridSettings.state(context)
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Category(s(R.string.feature_group_layout)))
        rows += listOfNotNull(e.row(context, R.string.feature_launcher_layout_unlock_title, R.string.feature_launcher_layout_unlock_summary))
        rows += SettingsAddonRow.Switch(GRID_ENABLED, s(R.string.launcher_custom_grid_title), "", grid.enabled)
        if (grid.enabled) rows += launcherGrid(context).filter { it !is SettingsAddonRow.Category }
        rows += SettingsAddonRow.Category(s(R.string.launcher_group_widgets))
        rows += SettingsAddonRow.Switch(WIDGET_LABELS, s(R.string.feature_launcher_hide_widget_labels_title),
            s(R.string.feature_launcher_hide_widget_labels_summary), LspConfig.isLauncherHideWidgetLabelsEnabled(context))
        if (oxygen15) return rows
        val search = LspConfig.getLauncherSearchBarMode(context)
        val searchModes = listOf(LspConfig.LAUNCHER_SEARCH_BAR_MODE_CHINA to R.string.feature_launcher_search_bar_mode_china,
            LspConfig.LAUNCHER_SEARCH_BAR_MODE_INTERNATIONAL to R.string.feature_launcher_search_bar_mode_international,
            LspConfig.LAUNCHER_SEARCH_BAR_MODE_OFF to R.string.feature_launcher_search_bar_mode_off)
        rows += SettingsAddonRow.Category(s(R.string.desktop_category_search))
        rows += SettingsAddonRow.Choice(SEARCH_MODE, s(R.string.feature_launcher_taskbar_search_box_title),
            s(R.string.feature_launcher_taskbar_search_box_summary), searchModes.map { s(it.second) }, searchModes.map { it.first.toString() }, search.toString())
        rows += searchWidth(context).filter { it !is SettingsAddonRow.Category }
        if (search != LspConfig.LAUNCHER_SEARCH_BAR_MODE_OFF) rows += SettingsAddonRow.Switch(SEARCH_COMPAT,
            s(R.string.feature_launcher_search_compatibility_title), s(R.string.feature_launcher_search_compatibility_summary),
            LspConfig.isLauncherSearchCompatibilityEnabled(context))
        val targets = listOf(LauncherIndicatorTap.BREENO to R.string.page_indicator_tap_breeno,
            LauncherIndicatorTap.GOOGLE_SEARCH to R.string.page_indicator_tap_google_search)
        rows += SettingsAddonRow.Category(s(R.string.launcher_group_page_indicator))
        rows += SettingsAddonRow.Choice(INDICATOR_TAP, s(R.string.page_indicator_tap_title), s(R.string.page_indicator_tap_summary),
            targets.map { s(it.second) }, targets.map { it.first.toString() }, LauncherIndicatorTap.read(context).toString())
        rows += SettingsAddonRow.Category(s(R.string.launcher_group_dock))
        rows += launcherFeatures(context, LauncherFeatureItems.dock)
        // LauncherDockRows: the corner style and radius sit in the dock card, under its switches.
        rows += dockCorners(context).filter { it !is SettingsAddonRow.Category }
        rows += SettingsAddonRow.Category(s(R.string.launcher_group_effects))
        rows += launcherFeatures(context, LauncherFeatureItems.effects)
        return rows
    }

    /** DesktopFeaturesPage, 아이콘 및 폴더. */
    private fun desktopIcons(context: Context, mode: FeaturePageMode, oxygen15: Boolean): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Category(s(R.string.custom_icon_size)))
        rows += customRows(context, Custom.Feature.DesktopIconSize)
        rows += iconMenu(context, null)
        rows += badges(context)
        rows += SettingsAddonRow.Category(s(R.string.launcher_group_folder))
        rows += customRows(context, Custom.Feature.FolderLayout) + customRows(context, Custom.Feature.FolderIconSize)
        rows += launcherFeatures(context, LauncherFeatureItems.folder)
        return rows
    }

    /** LauncherIconMenuSettingsGroup: 아이콘 상호작용 section. */
    private fun iconMenu(context: Context, available: Set<Int>?): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        fun shown(title: Int) = available == null || title in available
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Category(s(R.string.launcher_icon_interaction_group)))
        if (shown(R.string.launcher_disable_icon_menu_title)) rows += SettingsAddonRow.Switch(GESTURE + LauncherGestureSettings.MENU,
            s(R.string.launcher_disable_icon_menu_title), s(R.string.launcher_disable_icon_menu_summary), LauncherGestureSettings.menu(context))
        if (shown(R.string.launcher_widgets_menu_title)) rows += SettingsAddonRow.Switch(GESTURE + LauncherGestureSettings.WIDGETS,
            s(R.string.launcher_widgets_menu_title), s(R.string.launcher_widgets_menu_summary), LauncherGestureSettings.widgets(context))
        if (shown(R.string.launcher_icon_label_spacing_title)) {
            val spacing = LauncherGestureSettings.iconLabelSpacingEnabled(context)
            rows += SettingsAddonRow.Switch(GESTURE + LauncherGestureSettings.SPACING_ENABLED, s(R.string.launcher_icon_label_spacing_title),
                s(R.string.launcher_icon_label_spacing_summary), spacing)
            if (spacing) rows += SettingsAddonRow.Slider(SPACING_OFFSET, s(R.string.launcher_icon_label_spacing_offset), "",
                LauncherGestureRules.MIN_ICON_LABEL_SPACING, LauncherGestureRules.MAX_ICON_LABEL_SPACING,
                LauncherGestureSettings.iconLabelSpacingOffset(context), " dp", 0)
        }
        return rows
    }

    /** DesktopFeaturesPage, 최근 작업. */
    private fun desktopRecent(context: Context, mode: FeaturePageMode): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        val e = pageEntries(context, mode)
        val top = LauncherGestureSettings.top(context)
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Category(s(R.string.launcher_group_app_management)),
            SettingsAddonRow.Page(C.PAGE_ENABLED_PREFIX + FeaturePageMode.DesktopHiddenApps.name, s(R.string.hide_recent_apps_title),
                s(R.string.hide_recent_apps_summary)),
            SettingsAddonRow.Category(s(R.string.launcher_swipe_gesture_group)),
            SettingsAddonRow.Switch(GESTURE + LauncherGestureSettings.TOP, s(R.string.launcher_swipe_top_title), s(R.string.launcher_swipe_top_summary), top))
        if (top) rows += swipeTopWidth(context).filter { it !is SettingsAddonRow.Category }
        rows += SettingsAddonRow.Category(s(R.string.launcher_group_recent_interaction))
        rows += launcherFeatures(context, LauncherFeatureItems.recent)
        rows += listOfNotNull(e.row(context, R.string.feature_recent_task_radius_title))
        rows += recentRadius(context).filter { it !is SettingsAddonRow.Category }
        return rows
    }

    /** DesktopFeaturesPage, 홈 화면 페이지. */
    private fun desktopPages(context: Context, mode: FeaturePageMode, oxygen15: Boolean): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        val e = pageEntries(context, mode)
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Category(s(R.string.feature_group_minus_one)))
        // The -1 screen choice is written by the app's root actions; the row opens the app like the other app-only editors.
        // AssistantScreenRow: the app applies it with root; the same call runs here.
        val options = listOf(AssistantScreenOption.Shelf to R.string.event_shelf_option,
            AssistantScreenOption.Disabled to R.string.event_disable_option, AssistantScreenOption.Default to R.string.event_default_option)
        val current = runCatching { runBlocking { queryAssistantScreenOption() } }.getOrDefault(AssistantScreenOption.Default)
        rows += SettingsAddonRow.Choice(ASSISTANT, s(R.string.event_page_tool_title), s(R.string.event_page_tool_summary),
            options.map { s(it.second) }, options.map { it.first.name }, current.name)
        if (oxygen15) return rows
        rows += SettingsAddonRow.Category(s(R.string.launcher_group_pages))
        rows += launcherFeatures(context, LauncherFeatureItems.pages)
        return rows
    }

    /** SystemCustomizationRows: the feature switch, then its sliders while it is on. */
    private fun customRows(context: Context, feature: Custom.Feature): List<SettingsAddonRow> {
        val definition = systemCustomizationDefinition(feature)
        val version = SystemAdaptationVersion.ColorOs17
        val entry = EnabledFeatureCatalog.entries.firstOrNull { it.title == definition.title }
        val on = Custom.enabled(context, feature)
        val switch = entry?.let { entryRow(context, EnabledFeatureActions(), it, on, true) }
            ?.let { if (it is SettingsAddonRow.Switch) it.copy(summary = "") else it }
        return listOfNotNull(switch) + systemCustomization(context, definition.page).let { all ->
            // systemCustomization lists every enabled feature of the page with a header each; keep this feature's sliders.
            val start = all.indexOfFirst { it is SettingsAddonRow.Category && it.title == context.getString(definition.title) }
            if (start < 0) emptyList() else all.drop(start + 1).takeWhile { it !is SettingsAddonRow.Category }
        }
    }

    /** CouiSystemMaterialSettingsGroup: hide dividers, and the glass page on ColorOS 17. */
    private fun couiPage(context: Context, version: SystemAdaptationVersion): List<SettingsAddonRow> = buildList {
        add(SettingsAddonRow.Switch(COUI_DIVIDERS, context.getString(R.string.coui_hide_dividers_title), "",
            CouiDividerSettings.enabled(context)))
        if (version == SystemAdaptationVersion.ColorOs17) add(SettingsAddonRow.Page(C.PAGE_ENABLED_PREFIX + FeaturePageMode.SoftLightGlass.name,
            context.getString(R.string.soft_light_glass_title), ""))
    }

    /** SoftLightGlassPage + SoftLightGlassControls, row for row. */
    private fun softLightGlass(context: Context): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        val settings = SoftLightGlassSettings
        val on = settings.enabled(context)
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Switch(GLASS_ON, s(R.string.soft_light_glass_title),
            s(R.string.soft_light_glass_summary), on))
        if (!on) return rows
        val state = settings.read(context)
        val style = state.getValue(settings.STYLE)
        val lowPower = state[settings.LOW_POWER] == 1
        val styles = listOf(s(R.string.glass_style_soft), s(R.string.glass_style_liquid), "LiquidGlass", "Backdrop")
        rows += SettingsAddonRow.Choice(GLASS + settings.STYLE, s(R.string.glass_style), styles[style.coerceIn(styles.indices)],
            styles, styles.indices.map { it.toString() }, style.toString())
        rows += SettingsAddonRow.Switch(GLASS + settings.LOW_POWER, s(R.string.glass_low_power), s(R.string.glass_low_power_summary), lowPower)
        val rim = settings.rimLightKey(style)
        rows += SettingsAddonRow.Switch(GLASS + rim, s(R.string.glass_rim_light), "", state.getValue(rim) != 0)
        if (style == settings.LIQUID) rows += SettingsAddonRow.Page(C.PAGE_ENABLED_PREFIX + FeaturePageMode.LiquidGlass.name,
            s(R.string.lg_settings), s(R.string.lg_beta_notice))

        val custom = state[settings.CUSTOM] == 1
        val scopes = listOf(s(R.string.glass_scope_all), s(R.string.glass_scope_selected))
        rows += SettingsAddonRow.Category(s(R.string.glass_scope))
        rows += SettingsAddonRow.Choice(GLASS + settings.CUSTOM, s(R.string.glass_scope), scopes[if (custom) 1 else 0],
            scopes, listOf("0", "1"), if (custom) "1" else "0")
        if (custom) {
            val selected = state.getValue(settings.SELECTION)
            SoftLightGlassSettings.Scene.entries.forEach { scene ->
                rows += SettingsAddonRow.Switch(GLASS_SCENE + scene.name, s(scene.title), "", selected and scene.bit != 0)
            }
        }

        rows += SettingsAddonRow.Category(s(R.string.glass_optics))
        rows += SettingsAddonRow.Switch(GLASS + settings.KEEP_WHITE, s(R.string.glass_keep_white), "", state[settings.KEEP_WHITE] == 1)
        if (style != settings.LIQUID) SoftLightGlassSettings.Parameter.entries.forEach { p ->
            val response = p == SoftLightGlassSettings.Parameter.RESPONSE
            if (response && !lowPower) rows += SettingsAddonRow.Switch(GLASS + settings.GYRO, s(R.string.glass_gyro), "", state[settings.GYRO] == 1)
            if (!response || (state[settings.GYRO] == 1 && !lowPower)) {
                rows += SettingsAddonRow.Slider(GLASS + p.key, s(p.title), "", p.min, p.max, state.getValue(p.key),
                    if (p == SoftLightGlassSettings.Parameter.ANGLE) "°" else "%", p.default, currentValue(context), step = 5)
            }
        }
        return rows
    }

    /** Surface picked on the Liquid Glass page; the app keeps it on screen only, so does the add-on. */
    @Volatile private var liquidSurface = LiquidGlassTuning.Surface.DOCK

    /** LiquidGlassPage: adjustment, surface, optics sliders and tint. */
    private fun liquidGlass(context: Context): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        val prefs = LspPreferenceStore.prefs(context)
        val state = LiquidGlassTuning.defaults.mapValues { (key, fallback) -> prefs.getInt(key, fallback) }
        val unified = state.getValue(LiquidGlassTuning.UNIFIED) == 1
        val surface = if (unified) LiquidGlassTuning.Surface.ALL else liquidSurface
        val mode = state.getValue(surface.modeKey).coerceIn(0, LiquidGlassTuning.CUSTOM_TINT)
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Category(s(R.string.lg_beta_notice)))
        val adjust = listOf(s(R.string.lg_adjust_all), s(R.string.lg_adjust_separately))
        rows += SettingsAddonRow.Choice(GLASS + LiquidGlassTuning.UNIFIED, s(R.string.lg_adjustment), adjust[if (unified) 0 else 1],
            adjust, listOf("1", "0"), if (unified) "1" else "0")
        if (!unified) {
            val names = LiquidGlassTuning.surfaces.map { s(it.title) }
            rows += SettingsAddonRow.Choice(LG_SURFACE, s(R.string.lg_surface), s(liquidSurface.title),
                names, LiquidGlassTuning.surfaces.map { it.name }, liquidSurface.name)
        }
        fun slider(c: LiquidGlassTuning.Control) {
            val key = surface.key(c)
            rows += SettingsAddonRow.Slider(GLASS + key, s(c.title), "", c.range.first, c.range.last,
                state.getValue(key).coerceIn(c.range), "", surface.default(c), currentValue(context), divisor = c.divisor)
        }
        rows += SettingsAddonRow.Category(s(R.string.glass_optics))
        listOf(LiquidGlassTuning.Control.BEZEL, LiquidGlassTuning.Control.BLUR, LiquidGlassTuning.Control.SAMPLING,
            LiquidGlassTuning.Control.THICKNESS, LiquidGlassTuning.Control.INDEX, LiquidGlassTuning.Control.REFRACTION,
            LiquidGlassTuning.Control.SPECULAR).forEach(::slider)
        rows += SettingsAddonRow.Category(s(R.string.lg_tint))
        val tints = listOf(R.string.theme_mode_system, R.string.theme_mode_light, R.string.theme_mode_dark, R.string.lg_custom_color).map(::s)
        rows += SettingsAddonRow.Choice(GLASS + surface.modeKey, s(R.string.lg_tint), tints[mode], tints, tints.indices.map { it.toString() }, mode.toString())
        if (mode == 0 || mode == 1) slider(LiquidGlassTuning.Control.LIGHT)
        if (mode == 0 || mode == 2) slider(LiquidGlassTuning.Control.DARK)
        if (mode == LiquidGlassTuning.CUSTOM_TINT) {
            rows += colorRow(context, GLASS + surface.colorKey, R.string.lg_custom_color,
                state.getValue(surface.colorKey).toLong() and 0xffffffffL, systemDefault = false)
        }
        return rows
    }

    private fun setGlass(context: Context, key: String, value: Any?): SettingsAddonResult {
        val name = key.removePrefix(GLASS)
        val number = when (value) {
            is Boolean -> if (value) 1 else 0
            is Int -> value
            is String -> if (name.endsWith("tint_argb"))
                (if (value.isEmpty()) LiquidGlassTuning.DEFAULT_COLOR else runCatching { android.graphics.Color.parseColor(value) }.getOrNull())
                else value.toIntOrNull()
            else -> null
        } ?: return SettingsAddonResult(false)
        return ok(refresh = true) { SoftLightGlassSettings.save(context, name, number) }
    }

    /** Kind filter on the app-error list (0 = all); on screen only, like the app's. */
    @Volatile private var errorFilter = 0

    private fun errorKind(context: Context, kind: com.mi.onextbox.errors.AppErrorKind) = context.getString(when (kind) {
        com.mi.onextbox.errors.AppErrorKind.CRASH -> R.string.app_errors_crash
        com.mi.onextbox.errors.AppErrorKind.NATIVE -> R.string.app_errors_native
        com.mi.onextbox.errors.AppErrorKind.ANR -> R.string.app_errors_anr
    })

    private fun errorTime(time: Long): String = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        .format(java.time.Instant.ofEpochMilli(time).atZone(java.time.ZoneId.systemDefault()))

    /** AppErrorTrackingRoute: switch, kind filter, counts, one row per report (opens the detail), clear. */
    private fun appErrors(context: Context): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        val records = runCatching { com.mi.onextbox.errors.AppErrorRepository.list(context) }
            .onFailure { AppLogStore.w(TAG, "Add-on app errors read failed: ${it.message}") }.getOrDefault(emptyList())
        val kinds = com.mi.onextbox.errors.AppErrorKind.entries
        val kind = kinds.getOrNull(errorFilter - 1)
        val filtered = com.mi.onextbox.errors.AppErrorRules.filter(records, kind, "")
        val labels = listOf(s(R.string.app_errors_all)) + kinds.map { errorKind(context, it) }
        val rows = mutableListOf<SettingsAddonRow>(
            SettingsAddonRow.Switch(APP_ERRORS_ENABLED, s(R.string.app_errors_enable), s(R.string.app_errors_enable_summary),
                com.mi.onextbox.errors.AppErrorTrackingSettings.isEnabled(context)),
            SettingsAddonRow.Choice(APP_ERRORS_KIND, s(R.string.app_errors_kind), labels[errorFilter.coerceIn(labels.indices)],
                labels, labels.indices.map { it.toString() }, errorFilter.toString()),
            SettingsAddonRow.Category(context.getString(R.string.app_errors_counts,
                records.groupingBy { it.packageName }.eachCount().size, filtered.size, com.mi.onextbox.errors.AppErrorRules.MAX_RECORDS)),
        )
        rows += filtered.map { record ->
            SettingsAddonRow.Page(APP_ERROR_PAGE + record.id, record.appName.ifBlank { record.packageName },
                "${errorKind(context, record.kind)} · ${errorTime(record.time)}\n${record.summary.take(240)}", listOf(record.packageName))
        }
        if (records.isNotEmpty()) {
            rows += SettingsAddonRow.Category("")
            rows += SettingsAddonRow.Action(ACTION_APP_ERRORS_CLEAR, s(R.string.app_errors_clear), "", s(R.string.app_errors_clear_summary))
        }
        return rows
    }

    /** AppErrorDetailContent: copy/remove, then the event, app, environment and stack groups as plain rows. */
    private fun appErrorDetail(context: Context, id: Long): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        val value = runCatching { com.mi.onextbox.errors.AppErrorRepository.detail(context, id) }.getOrNull()
            ?: return listOf(SettingsAddonRow.Info(s(R.string.app_errors_missing), ""))
        val meta = value.metadata
        fun MutableList<SettingsAddonRow>.info(title: Int, text: String) { if (text.isNotBlank()) add(SettingsAddonRow.Info(s(title), text)) }
        return buildList {
            add(SettingsAddonRow.Info(value.appName.ifBlank { value.packageName }, value.packageName, listOf(value.packageName)))
            add(SettingsAddonRow.Action(ACTION_APP_ERROR_COPY + id, s(R.string.app_errors_copy), ""))
            add(SettingsAddonRow.Category(s(R.string.app_errors_event_info)))
            info(R.string.app_errors_kind, errorKind(context, value.kind))
            info(R.string.app_errors_time, errorTime(value.time))
            info(R.string.app_errors_reason, value.summary)
            info(R.string.app_errors_exception, meta.exceptionClass)
            info(R.string.app_errors_message, meta.exceptionMessage)
            info(R.string.app_errors_location, meta.location())
            info(R.string.app_errors_activity, meta.activity)
            add(SettingsAddonRow.Category(s(R.string.app_errors_app_info)))
            info(R.string.app_errors_package, value.packageName)
            info(R.string.app_errors_process, value.processName)
            info(R.string.app_errors_version, value.version)
            info(R.string.app_errors_user, (value.uid / 100_000).toString())
            add(SettingsAddonRow.Category(s(R.string.app_errors_stack)))
            add(SettingsAddonRow.Info(if (value.truncated) s(R.string.app_errors_truncated) else "",
                value.detail.ifBlank { s(R.string.app_errors_no_stack) }.take(12_000)))
        }
    }

    @Volatile private var pushFilter = com.mi.onextbox.push.PushFilter.All
    @Volatile private var pushRequested = 0L

    /** PushMonitorPage: filter, status notice, one row per app with its registration and last push. */
    private fun pushMonitor(context: Context): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        // Like the app on open: ask MCS for a fresh snapshot, at most once a minute.
        if (android.os.SystemClock.elapsedRealtime() - pushRequested > 60_000 || pushRequested == 0L) requestPush(context)
        val view = runCatching { com.mi.onextbox.push.PushMonitorRepository.read(context) }.getOrNull()
        val filters = com.mi.onextbox.push.PushFilter.entries
        val labels = filters.map { s(when (it) {
            com.mi.onextbox.push.PushFilter.All -> R.string.push_monitor_all
            com.mi.onextbox.push.PushFilter.Registered -> R.string.push_monitor_registered
            com.mi.onextbox.push.PushFilter.Unregistered -> R.string.push_monitor_unregistered
        }) }
        val rows = mutableListOf<SettingsAddonRow>(
            SettingsAddonRow.Choice(PUSH_FILTER, s(R.string.settings_addon_filter), labels[pushFilter.ordinal], labels, filters.map { it.name }, pushFilter.name),
            SettingsAddonRow.Action(ACTION_PUSH_REFRESH, s(R.string.push_monitor_refresh), ""),
        )
        val notice = when {
            view == null -> s(R.string.push_monitor_read_failed)
            !view.mcsInstalled -> s(R.string.push_monitor_no_mcs)
            view.snapshot.time == 0L -> s(R.string.push_monitor_unavailable)
            !view.snapshot.complete -> s(R.string.push_monitor_incomplete)
            else -> null
        }
        notice?.let { rows += SettingsAddonRow.Info(it, "") }
        val shown = view?.let { com.mi.onextbox.push.PushMonitorRules.shown(it.apps, "", pushFilter) }.orEmpty()
        rows += SettingsAddonRow.Category("")
        if (shown.isEmpty()) rows += SettingsAddonRow.Info(s(R.string.push_monitor_empty), "")
        val now = System.currentTimeMillis()
        rows += shown.map { app ->
            val state = s(when (app.registration) {
                com.mi.onextbox.push.PushRegistration.Registered -> R.string.push_monitor_registered
                com.mi.onextbox.push.PushRegistration.Unregistered -> R.string.push_monitor_unregistered
                com.mi.onextbox.push.PushRegistration.Unknown -> R.string.push_monitor_unknown
                com.mi.onextbox.push.PushRegistration.SystemService -> R.string.push_monitor_system_service
            })
            val last = if (app.packageName == com.mi.onextbox.push.MCS_PACKAGE) null
                else context.getString(R.string.push_monitor_last_push, if (app.lastPush > 0)
                    android.text.format.DateUtils.getRelativeTimeSpanString(app.lastPush, now, android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()
                    else s(R.string.push_monitor_no_record))
            SettingsAddonRow.Info("${app.label} · $state", listOfNotNull(app.packageName, last).joinToString("\n"), listOf(app.packageName))
        }
        rows += SettingsAddonRow.Info("", s(R.string.push_monitor_privacy))
        return rows
    }

    private fun requestPush(context: Context) {
        pushRequested = android.os.SystemClock.elapsedRealtime()
        runCatching { com.mi.onextbox.push.PushMonitorRepository.requestRefresh(context, java.util.UUID.randomUUID().toString()) }
    }

    // NotificationBatchPage keeps these on screen only; the add-on keeps them while the app process lives.
    @Volatile private var batchTypes = setOf(NotificationPermissionKind.Notifications, NotificationPermissionKind.Banner,
        NotificationPermissionKind.LockScreen)
    @Volatile private var batchSelected = emptySet<String>()
    @Volatile private var batchApps = emptyList<Pair<String, String>>()
    @Volatile private var batchStates = emptyList<NotificationAppState>()
    @Volatile private var batchReadFailed = false
    @Volatile private var batchLoading = false

    private fun batchKind(kind: NotificationPermissionKind) = when (kind) {
        NotificationPermissionKind.Notifications -> R.string.notification_batch_notifications
        NotificationPermissionKind.Banner -> R.string.notification_batch_banner
        NotificationPermissionKind.LockScreen -> R.string.notification_batch_lock_screen
        NotificationPermissionKind.Silent -> R.string.notification_batch_silent
        NotificationPermissionKind.LiveActivity -> R.string.notification_batch_live_activity
    }

    private fun batchStatus(kind: NotificationPermissionKind, value: Int?): Int {
        val active = if (kind == NotificationPermissionKind.Silent) value == -1
            else value == 1 || (kind == NotificationPermissionKind.LockScreen && value == 0)
        return when {
            value == null -> R.string.notification_batch_unknown
            kind == NotificationPermissionKind.LockScreen && value == 0 -> R.string.notification_batch_private
            value == -1000 -> R.string.notification_batch_default
            kind == NotificationPermissionKind.Silent && value == 0 -> R.string.notification_batch_default
            active -> R.string.notification_batch_on
            else -> R.string.notification_batch_off
        }
    }

    /** Reads the app list and every app's notification permissions through the root service, like the app on open. */
    private fun loadBatch(context: Context) {
        batchReadFailed = false
        runCatching {
            val collator = java.text.Collator.getInstance(java.util.Locale.getDefault())
            val apps = com.mi.onextbox.ui.screens.ManageableAppCatalog.load(context, java.util.Locale.getDefault())
                .sortedWith { a, b -> collator.compare(a.label, b.label) }
            batchApps = apps.map { it.packageName to it.label }
            batchStates = runBlocking { NotificationBatchClient.inspect(context, apps.map { NotificationAppTarget(it.packageName, it.uid) }) }
            batchSelected = batchSelected.filterTo(mutableSetOf()) { name -> batchStates.any { it.target.packageName == name && it.issue == null } }
            runBlocking { NotificationBatchOperations.loadUndo(context) }
        }.onFailure {
            batchReadFailed = true
            AppLogStore.w(TAG, "Add-on notification batch read failed: ${it.message}")
        }
    }

    /** NotificationBatchPage: permission types, result, actions, then every app as a switch with its permission states. */
    private fun notificationBatch(context: Context): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        val operation = NotificationBatchOperations.state.value
        // The settings page is built on Settings' main thread; the root read can take seconds, so it runs aside
        // and the refresh row (which runs on the add-on worker) shows the result.
        if (batchStates.isEmpty() && !operation.busy && !batchReadFailed && !batchLoading) {
            batchLoading = true
            Thread({ try { loadBatch(context) } finally { batchLoading = false } }, "AddonNotificationBatch").start()
        }
        val states = batchStates.associateBy { it.target.packageName }
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Category(s(R.string.notification_batch_types)))
        NotificationPermissionKind.entries.forEach { kind ->
            rows += SettingsAddonRow.Switch(NB_TYPE + kind.name, s(batchKind(kind)), "", kind in batchTypes, enabled = !operation.busy)
        }
        if (operation.busy || operation.failed || operation.report != null) {
            rows += SettingsAddonRow.Category("")
            rows += SettingsAddonRow.Info(s(when {
                operation.busy -> R.string.notification_batch_applying
                operation.failed -> R.string.notification_batch_action_failed
                else -> R.string.notification_batch_result
            }), operation.report?.let { context.getString(R.string.notification_batch_result_counts, it.changes.size, it.unchanged, it.failed) }.orEmpty())
        }
        val typeLabels = NotificationPermissionKind.entries.filter { it in batchTypes }.map { s(batchKind(it)) }.joinToString(" · ")
        rows += SettingsAddonRow.Category(context.getString(R.string.notification_batch_selected, batchSelected.size, batchApps.size))
        if (batchReadFailed) rows += SettingsAddonRow.Action(ACTION_NB_REFRESH, s(R.string.notification_batch_read_failed), "")
        else rows += SettingsAddonRow.Action(ACTION_NB_REFRESH, s(R.string.notification_batch_refresh), "")
        val eligible = batchStates.filter { it.issue == null && batchTypes.any(it.values::containsKey) }.map { it.target.packageName }.toSet()
        rows += SettingsAddonRow.Action(ACTION_NB_SELECT, s(if (eligible.isNotEmpty() && eligible.all { it in batchSelected })
            R.string.notification_batch_clear_selection else R.string.notification_batch_select_visible), "")
        if (batchSelected.isNotEmpty() && batchTypes.isNotEmpty() && !operation.busy) {
            val confirm = context.getString(R.string.notification_batch_confirm, batchSelected.size, typeLabels)
            rows += SettingsAddonRow.Action(ACTION_NB_ENABLE, s(R.string.notification_batch_enable), "", confirm)
            rows += SettingsAddonRow.Action(ACTION_NB_DISABLE, s(R.string.notification_batch_disable), "", confirm)
        }
        if (operation.undo.isNotEmpty() && !operation.busy) rows += SettingsAddonRow.Action(ACTION_NB_UNDO,
            s(R.string.notification_batch_undo), "", s(R.string.notification_batch_undo_confirm))
        rows += SettingsAddonRow.Category("")
        if (batchApps.isEmpty()) rows += SettingsAddonRow.Info(s(when {
            batchReadFailed -> R.string.notification_batch_read_failed
            batchLoading || batchStates.isEmpty() -> R.string.notification_batch_loading
            else -> R.string.notification_batch_empty
        }), "")
        rows += batchApps.map { (pkg, label) ->
            val state = states[pkg]
            val summary = state?.issue?.let { s(when (it) {
                NotificationBatchIssue.Protected -> R.string.notification_batch_protected
                NotificationBatchIssue.IdentityChanged -> R.string.notification_batch_identity_changed
                NotificationBatchIssue.StateChanged -> R.string.notification_batch_state_changed
                else -> R.string.notification_batch_unavailable
            }) } ?: NotificationPermissionKind.entries.filter { it in batchTypes }
                .joinToString(" · ") { "${s(batchKind(it))} ${s(batchStatus(it, state?.values?.get(it)))}" }
            SettingsAddonRow.Switch(NB_APP + pkg, label, summary, pkg in batchSelected,
                enabled = state?.issue == null && !operation.busy, icons = listOf(pkg))
        }
        return rows
    }

    /** Starts a batch change and waits for it (on the add-on's worker thread) so the page shows the result. */
    private fun runBatch(context: Context, plan: List<NotificationMutation>, undoing: Boolean): SettingsAddonResult {
        if (plan.isEmpty()) return SettingsAddonResult(false, context.getString(R.string.notification_batch_no_permissions))
        NotificationBatchOperations.start(context, plan, undoing)
        val deadline = android.os.SystemClock.elapsedRealtime() + 60_000
        Thread.sleep(200)
        while (NotificationBatchOperations.state.value.busy && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(250)
        loadBatch(context)
        return SettingsAddonResult(true, refresh = true)
    }

    /**
     * StatusBarIconOrderPage: reset, then each icon numbered; its ↑/↓ buttons become a stock list (위로 / 아래로).
     * Mobile is followed by the SIM order switch and the two SIM rows, like the app.
     */
    private fun iconOrder(context: Context): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        val value = StatusBarLayoutSettings.state(context)
        val editable = value.orderEnabled
        fun move(key: String, title: String, index: Int, last: Int): SettingsAddonRow {
            if (!editable) return SettingsAddonRow.Info(title, "")
            val labels = buildList { if (index > 0) add(s(R.string.statusbar_order_up)); if (index < last) add(s(R.string.statusbar_order_down)) }
            val values = buildList { if (index > 0) add("up"); if (index < last) add("down") }
            return SettingsAddonRow.Choice(key, title, "", labels, values, "")
        }
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Category(s(R.string.statusbar_order_groups)))
        if (editable) rows += SettingsAddonRow.Action(ACTION_SB_ORDER_RESET, s(R.string.statusbar_order_reset), "")
        value.order.forEachIndexed { index, slot ->
            rows += move(SB_ORDER + index, "${index + 1}. ${s(com.mi.onextbox.ui.screens.statusBarSlotTitle(slot))}", index, value.order.lastIndex)
            if (slot == "mobile") {
                rows += SettingsAddonRow.Switch(SB_SIM_ENABLED, s(R.string.statusbar_sim_order_title), "", value.simEnabled, enabled = editable)
                if (editable && value.simEnabled) value.simOrder.forEachIndexed { simIndex, sim ->
                    rows += move(SB_SIM_ORDER + simIndex, s(if (sim == 0) R.string.statusbar_sim1 else R.string.statusbar_sim2),
                        simIndex, value.simOrder.lastIndex)
                }
            }
        }
        return rows
    }

    private fun setIconOrder(context: Context, key: String, value: Any?): SettingsAddonResult {
        val state = StatusBarLayoutSettings.state(context)
        if (key == SB_SIM_ENABLED) return ok(refresh = true) { StatusBarLayoutSettings.saveSimOrder(context, value as Boolean, state.simOrder) }
        val step = when (value) { "up" -> -1; "down" -> 1; else -> return SettingsAddonResult(false) }
        fun <T> List<T>.moved(index: Int) = toMutableList().apply { add(index + step, removeAt(index)) }
        return if (key.startsWith(SB_SIM_ORDER)) {
            val index = key.removePrefix(SB_SIM_ORDER).toIntOrNull()?.takeIf { it in state.simOrder.indices && it + step in state.simOrder.indices }
                ?: return SettingsAddonResult(false)
            ok(refresh = true) { StatusBarLayoutSettings.saveSimOrder(context, state.simEnabled, state.simOrder.moved(index)) }
        } else {
            val index = key.removePrefix(SB_ORDER).toIntOrNull()?.takeIf { it in state.order.indices && it + step in state.order.indices }
                ?: return SettingsAddonResult(false)
            ok(refresh = true) { StatusBarLayoutSettings.saveOrder(context, state.order.moved(index)) }
        }
    }

    /** EsimDiagnosticsPage: the snapshot cards as rows, plus the refresh row with the last update time. */
    private fun esimDiagnostics(context: Context): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        val snapshot = EsimDiagnosticsStore.read(context)
        val googleEsim = RegionalAppPackages.googleEsim(context)
        val unknown = s(R.string.feature_esim_diag_unknown)
        val on = s(R.string.feature_esim_diag_on)
        val off = s(R.string.feature_esim_diag_off)
        val normal = s(R.string.feature_esim_diag_normal)
        fun text(value: String?) = value?.takeIf { it.isNotBlank() } ?: unknown
        fun state(value: Boolean?) = when (value) { true -> on; false -> off; null -> unknown }
        fun support(value: Boolean?) = when (value) { true -> s(R.string.feature_esim_diag_yes); false -> s(R.string.feature_esim_diag_no); null -> unknown }
        val rows = mutableListOf<SettingsAddonRow>()
        if (snapshot == null || !snapshot.hookReady) {
            rows += SettingsAddonRow.Info(s(R.string.feature_esim_diagnostics_waiting_title), s(R.string.feature_esim_diagnostics_waiting_summary))
        } else {
            val power = when (snapshot.powerState) { "on" -> on; "off" -> off; else -> unknown }
            val memory = "NV ${snapshot.freeNonVolatileMemory?.toString() ?: unknown} · V ${snapshot.freeVolatileMemory?.toString() ?: unknown}"
            rows += SettingsAddonRow.Info(s(R.string.feature_esim_diagnostics_euicc_title),
                if (googleEsim) context.getString(R.string.esim_google_euicc_summary, text(snapshot.eidMasked), text(snapshot.firmwareVersion), support(snapshot.mepSupported))
                else context.getString(R.string.feature_esim_diagnostics_euicc_summary, power, text(snapshot.eidMasked), text(snapshot.firmwareVersion),
                    text(snapshot.ppVersion), text(snapshot.svn), support(snapshot.mepSupported), memory))
            rows += SettingsAddonRow.Info(s(R.string.feature_esim_diagnostics_profiles_title),
                if (googleEsim) context.getString(R.string.esim_google_profiles_summary, snapshot.profileCount?.toString() ?: unknown,
                    snapshot.enabledProfileCount?.toString() ?: unknown)
                else context.getString(R.string.feature_esim_diagnostics_profiles_summary, snapshot.profileCount?.toString() ?: unknown,
                    snapshot.operationalProfileCount?.toString() ?: unknown, snapshot.enabledProfileCount?.toString() ?: unknown,
                    snapshot.profileLimit?.toString() ?: unknown, if (LspConfig.isEsimProfileLimitBypassEnabled(context)) on else off))
            snapshot.profiles.forEachIndexed { index, profile ->
                val type = when (profile.profileClass) {
                    0 -> s(R.string.feature_esim_diag_profile_test)
                    1 -> s(R.string.feature_esim_diag_profile_provisioning)
                    2 -> s(R.string.feature_esim_diag_profile_operational)
                    else -> unknown
                }
                // Formatted here instead of getString(id, args): lint matched the next call's arguments to this
                // string (StringFormatMatches) and failed the build.
                val title = String.format(s(R.string.feature_esim_diagnostics_profile_item_title), index + 1)
                rows += SettingsAddonRow.Info(title,
                    context.getString(R.string.feature_esim_diagnostics_profile_item_summary, text(profile.displayName),
                        text(profile.serviceProviderName), text(profile.iccidMasked), if (profile.enabled) on else off, type,
                        profile.portIndex?.toString() ?: unknown))
            }
            val binding = snapshot.bindingResult.takeIf { it.isNotBlank() }
                ?.let { if (it == "9000") normal else context.getString(R.string.feature_esim_diag_abnormal_code, it) } ?: unknown
            rows += SettingsAddonRow.Info(s(R.string.feature_esim_diagnostics_environment_title),
                if (googleEsim) context.getString(R.string.esim_google_environment_summary, state(snapshot.networkAvailable),
                    text(snapshot.networkCountries), state(snapshot.locationEnabled))
                else context.getString(R.string.feature_esim_diagnostics_environment_summary, state(snapshot.networkAvailable),
                    text(snapshot.networkCountries), state(snapshot.locationEnabled), binding, text(snapshot.smdpAddress)))
            val download = when (val code = snapshot.lastDownloadResult) {
                null -> s(R.string.feature_esim_diag_not_recorded)
                0 -> normal
                -1 -> s(R.string.feature_esim_diag_result_invalid_code)
                1020 -> s(R.string.feature_esim_diag_result_no_network)
                1021 -> s(R.string.feature_esim_diag_result_unknown_smdp)
                1022 -> s(R.string.feature_esim_diag_result_domestic_profile_abroad)
                1023 -> s(R.string.feature_esim_diag_result_location_permission)
                1024 -> s(R.string.feature_esim_diag_result_location_unknown)
                1025 -> s(R.string.feature_esim_diag_result_location_off)
                1026 -> s(R.string.feature_esim_diag_result_profile_limit)
                1027 -> s(R.string.feature_esim_diag_result_profile_query)
                1028 -> s(R.string.feature_esim_diag_result_euicc_open)
                1030 -> s(R.string.feature_esim_diag_result_country_check)
                1031 -> s(R.string.feature_esim_diag_result_binding)
                else -> context.getString(R.string.feature_esim_diag_result_code, code)
            }
            rows += SettingsAddonRow.Info(s(R.string.feature_esim_diagnostics_module_title),
                context.getString(R.string.feature_esim_diagnostics_module_summary,
                    if (LspConfig.isEsimRegionRestrictionBypassEnabled(context)) on else off,
                    if (LspConfig.isEsimConfirmationCodePromptEnabled(context)) on else off, download))
        }
        val updated = snapshot?.capturedAtMillis?.takeIf { it > 0L }
            ?.let { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM).format(java.util.Date(it)) } ?: unknown
        rows += SettingsAddonRow.Action(ACTION_ESIM_REFRESH, s(R.string.feature_esim_diagnostics_refresh_title),
            context.getString(R.string.feature_esim_diagnostics_last_update, updated))
        return rows
    }

    /** Like the app's refresh: ask for a new snapshot, then wait up to ~12 s for one newer than the request. */
    private fun refreshEsim(context: Context): SettingsAddonResult {
        val requested = System.currentTimeMillis()
        runCatching { EsimDiagnosticsStore.requestRefresh(context) }
        repeat(16) { attempt ->
            Thread.sleep(if (attempt == 0) 300L else 750L)
            if ((EsimDiagnosticsStore.read(context)?.capturedAtMillis ?: 0L) >= requested) return SettingsAddonResult(true, refresh = true)
        }
        return SettingsAddonResult(true, refresh = true)
    }

    /** Last driver read; the read needs root and can take seconds, so the page shows this and refreshes aside. */
    @Volatile private var touchState: TouchSamplingState? = null
    @Volatile private var touchReading = false

    private fun touchStatus(state: TouchSamplingState) = when (state.error) {
        "root" -> R.string.feature_touch_rate_root_required
        "hal_unsupported" -> R.string.feature_touch_rate_node_unsupported
        "hal" -> R.string.feature_touch_rate_hal_failed
        "config" -> R.string.feature_touch_rate_no_config
        "config_ambiguous" -> R.string.feature_touch_rate_config_ambiguous
        "backend_unknown" -> R.string.feature_touch_rate_backend_unknown
        "read" -> R.string.feature_touch_rate_read_failed
        else -> R.string.feature_touch_rate_read_only
    }

    private fun touchPresetName(context: Context, preset: TouchRatePreset): String {
        val name = preset.hz?.let { "$it Hz" } ?: context.getString(R.string.feature_touch_rate_mode_name, preset.index)
        return if (preset.isIstMode) "$name · ${context.getString(R.string.feature_touch_rate_ist)}" else name
    }

    private fun touchPresets(state: TouchSamplingState?) = state?.presets?.filter { preset ->
        preset.index > 0 && (state.defaultChipValue == null || preset.chipValue != state.defaultChipValue)
    }.orEmpty()

    /** TouchSamplingPage, card for card: notice, status, presets, restore/refresh, settings, diagnostics. */
    private fun touchSampling(context: Context): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        val snapshot = touchState
        if (snapshot == null && !touchReading) {
            touchReading = true
            Thread({ try { touchState = runBlocking { TouchSamplingController.read() } } finally { touchReading = false } }, "AddonTouchRate").start()
        }
        val canChange = snapshot?.canWrite == true && snapshot.backendId != null
        val presets = touchPresets(snapshot)
        val rows = mutableListOf<SettingsAddonRow>(
            SettingsAddonRow.Info(s(R.string.feature_touch_rate_tip_title),
                s(R.string.feature_touch_rate_device_notice) + "\n\n" + s(R.string.feature_touch_rate_driver_note)),
            SettingsAddonRow.Category(s(R.string.feature_touch_rate_status_group)),
        )
        when {
            snapshot == null -> rows += SettingsAddonRow.Info(s(R.string.feature_touch_rate_loading), "")
            !snapshot.available -> rows += SettingsAddonRow.Info(s(touchStatus(snapshot)), "")
            else -> {
                val current = snapshot.presets.firstOrNull { it.index == snapshot.currentIndex }
                val name = when {
                    snapshot.currentIndex == 0 -> s(R.string.feature_touch_rate_default)
                    current != null -> touchPresetName(context, current)
                    snapshot.currentIndex != null -> context.getString(R.string.feature_touch_rate_mode_name, snapshot.currentIndex)
                    else -> s(R.string.feature_touch_rate_unknown)
                }
                val detail = if (snapshot.currentIndex != null && snapshot.currentChipValue != null) {
                    val text = context.getString(R.string.feature_touch_rate_preset_summary, snapshot.currentIndex, snapshot.currentChipValue)
                    if (snapshot.currentIndex != 0 && snapshot.currentChipValue == snapshot.defaultChipValue)
                        "$text · ${s(R.string.feature_touch_rate_same_chip_as_default)}" else text
                } else s(R.string.feature_touch_rate_unknown)
                rows += SettingsAddonRow.Info(s(R.string.feature_touch_rate_current), "$name · $detail")
                val known = presets.mapNotNull { it.hz }
                val range = when {
                    known.isNotEmpty() -> context.getString(R.string.feature_touch_rate_range_value, known.min(), known.max())
                    presets.isNotEmpty() -> context.getString(R.string.feature_touch_rate_modes_without_labels, presets.size)
                    snapshot.presets.isNotEmpty() -> s(R.string.feature_touch_rate_no_distinct_presets)
                    else -> s(R.string.feature_touch_rate_no_config)
                }
                rows += SettingsAddonRow.Info(s(R.string.feature_touch_rate_range),
                    if (known.isNotEmpty() && known.size < presets.size) "$range\n${s(R.string.feature_touch_rate_unlabeled_note)}" else range)
            }
        }
        if (snapshot?.available == true && !canChange) {
            rows += SettingsAddonRow.Category("")
            rows += SettingsAddonRow.Info(s(touchStatus(snapshot)), "")
        }
        if (snapshot?.canWrite == true && TouchSamplingPreferences.readSelectedPreset(context) != null &&
            TouchSamplingPreferences.readSelectedBackendId(context) != snapshot.backendId) {
            rows += SettingsAddonRow.Category("")
            rows += SettingsAddonRow.Info(s(R.string.feature_touch_rate_tip_title), s(R.string.feature_touch_rate_backend_changed))
        }
        if (snapshot != null && presets.isNotEmpty()) {
            rows += SettingsAddonRow.Category(s(R.string.feature_touch_rate_presets_group))
            presets.forEach { preset ->
                val detail = context.getString(R.string.feature_touch_rate_preset_summary, preset.index, preset.chipValue)
                val summary = if (snapshot.currentIndex == preset.index) "${s(R.string.feature_touch_rate_active)} · $detail" else detail
                rows += if (canChange) SettingsAddonRow.Action(ACTION_TOUCH_PRESET + preset.index, touchPresetName(context, preset), summary)
                    else SettingsAddonRow.Info(touchPresetName(context, preset), summary)
            }
        }
        rows += SettingsAddonRow.Category("")
        if (canChange) rows += SettingsAddonRow.Action(ACTION_TOUCH_RESTORE, s(R.string.feature_touch_rate_restore), "")
        rows += SettingsAddonRow.Action(ACTION_TOUCH_REFRESH, s(R.string.feature_touch_rate_refresh), "")
        if (snapshot != null) {
            val autoStart = TouchSamplingPreferences.readAutoStartEnabled(context)
            rows += SettingsAddonRow.Category(s(R.string.tab_settings))
            rows += SettingsAddonRow.Switch(TOUCH_OVERRIDE, s(R.string.feature_touch_rate_override_title), s(R.string.feature_touch_rate_override_summary),
                snapshot.overrideEnabled, enabled = canChange || snapshot.overrideEnabled)
            rows += SettingsAddonRow.Switch(TOUCH_AUTO_START, s(R.string.feature_touch_rate_auto_start), "", autoStart,
                enabled = canChange || autoStart)
        }
        rows += SettingsAddonRow.Category(s(R.string.feature_touch_rate_diagnostics_group))
        snapshot?.backendLabel?.let { rows += SettingsAddonRow.Info(s(R.string.feature_touch_rate_backend), it) }
        snapshot?.configSource?.let { rows += SettingsAddonRow.Info(s(R.string.feature_touch_rate_config_source), it) }
        rows += SettingsAddonRow.Info(s(R.string.feature_touch_rate_diagnostics_notice),
            snapshot?.diagnostic?.takeIf { it.isNotBlank() } ?: s(R.string.feature_touch_rate_diagnostics_unavailable))
        if (!snapshot?.diagnostic.isNullOrBlank()) rows += SettingsAddonRow.Action(ACTION_TOUCH_COPY, s(R.string.feature_touch_rate_copy_diagnostics), "")
        return rows
    }

    /** showResult in the app: keep the chosen preset for boot, then tell how it went. */
    private fun touchResult(context: Context, result: TouchRateApplyResult): SettingsAddonResult {
        touchState = result.state
        val selected = result.selected
        if (result.accepted) {
            if (selected == null) TouchSamplingPreferences.clearSelectedPreset(context)
            else TouchSamplingPreferences.saveSelectedPreset(context, selected, result.state.backendId)
        }
        val message = when {
            !result.accepted -> context.getString(R.string.feature_touch_rate_apply_failed)
            selected == null -> context.getString(R.string.feature_touch_rate_restore_success)
            selected.hz != null -> context.getString(R.string.feature_touch_rate_apply_success, selected.hz)
            else -> context.getString(R.string.feature_touch_rate_apply_mode_success, selected.index)
        }
        return SettingsAddonResult(result.accepted, message, refresh = true)
    }

    private fun touchAction(context: Context, key: String): SettingsAddonResult? {
        val snapshot = touchState
        return when {
            key == ACTION_TOUCH_REFRESH -> {
                touchState = runBlocking { TouchSamplingController.read() }
                SettingsAddonResult(true, refresh = true)
            }
            key == ACTION_TOUCH_RESTORE -> touchResult(context, runBlocking { TouchSamplingController.restoreDefault(snapshot?.backendId) })
            key.startsWith(ACTION_TOUCH_PRESET) -> {
                val index = key.removePrefix(ACTION_TOUCH_PRESET).toIntOrNull() ?: return SettingsAddonResult(false)
                touchResult(context, runBlocking { TouchSamplingController.applyPreset(index, snapshot?.backendId, context) })
            }
            key == ACTION_TOUCH_COPY -> {
                val report = snapshot?.diagnostic?.takeIf { it.isNotBlank() } ?: return SettingsAddonResult(false)
                runCatching {
                    requireNotNull(context.getSystemService(android.content.ClipboardManager::class.java)).setPrimaryClip(
                        android.content.ClipData.newPlainText(context.getString(R.string.feature_touch_rate_diagnostics_group), report))
                }.fold({ SettingsAddonResult(true, context.getString(R.string.feature_touch_rate_diagnostics_copied)) }, { SettingsAddonResult(false) })
            }
            else -> null
        }
    }

    private fun setTouch(context: Context, key: String, enabled: Boolean): SettingsAddonResult {
        val snapshot = touchState ?: return SettingsAddonResult(false, refresh = true)
        if (key == TOUCH_OVERRIDE) {
            val result = runBlocking { TouchSamplingController.setOverrideEnabled(context, enabled, if (enabled) snapshot.backendId else null) }
            touchState = result.state
            return SettingsAddonResult(result.accepted, context.getString(when {
                result.needsPreset -> R.string.feature_touch_rate_override_need_preset
                !result.accepted -> R.string.feature_touch_rate_override_failed
                enabled -> R.string.feature_touch_rate_override_on
                else -> R.string.feature_touch_rate_override_off
            }), refresh = true)
        }
        // Auto start: needs a preset for the current backend, like the app.
        val presets = touchPresets(snapshot)
        val saved = TouchSamplingPreferences.readSelectedPreset(context)
        val savedBackend = TouchSamplingPreferences.readSelectedBackendId(context)
        val preset = saved?.takeIf { savedBackend == snapshot.backendId && it in presets } ?: presets.firstOrNull { it.index == snapshot.currentIndex }
        return when {
            enabled && saved != null && savedBackend != snapshot.backendId ->
                SettingsAddonResult(false, context.getString(R.string.feature_touch_rate_backend_changed), refresh = true)
            enabled && preset == null -> SettingsAddonResult(false, context.getString(R.string.feature_touch_rate_override_need_preset), refresh = true)
            else -> ok(refresh = true) {
                if (enabled && preset != null) TouchSamplingPreferences.saveSelectedPreset(context, preset, snapshot.backendId)
                TouchSamplingPreferences.setAutoStartEnabled(context, enabled)
            }
        }
    }

    private const val HIDDEN_APPS = "hidden"
    private const val FLUID_APPS = "fluid"

    /**
     * PackageSelectionPage (숨긴 앱, 플루이드 미디어 앱): the feature switch, then every app as a switch with its icon,
     * chosen apps first, like the app's list.
     */
    private fun appPicker(context: Context, list: String): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        val hidden = list == HIDDEN_APPS
        val selected = if (hidden) HideRecentAppsSettings.packages(context) else FluidCloudMediaSettings.packages(context)
        val enabled = if (hidden) HideRecentAppsSettings.enabled(context) else FluidCloudMediaSettings.isEnabled(context)
        val apps = runCatching { com.mi.onextbox.ui.screens.ManageableAppCatalog.load(context, java.util.Locale.getDefault()) }
            .onFailure { AppLogStore.w(TAG, "Add-on app list failed: ${it.message}") }.getOrDefault(emptyList())
        val labels = apps.associate { it.packageName to it.label }
        val order = (selected + apps.map { it.packageName }).distinct()
            .sortedWith(compareBy<String>({ it !in selected }, { (labels[it] ?: it).lowercase() }))
        val rows = mutableListOf<SettingsAddonRow>(
            SettingsAddonRow.Switch(APPS_ENABLED + list, s(if (hidden) R.string.hide_recent_apps_title else R.string.fluid_media_blacklist_title),
                s(if (hidden) R.string.hide_recent_apps_summary else R.string.fluid_media_blacklist_summary), enabled),
            SettingsAddonRow.Category(context.getString(R.string.fluid_media_selected_count, selected.size)))
        rows += order.map { pkg ->
            SettingsAddonRow.Switch("$APPS$list.$pkg", labels[pkg] ?: pkg, pkg, pkg in selected, icons = listOf(pkg))
        }
        return rows
    }

    private fun setApp(context: Context, key: String, on: Boolean): SettingsAddonResult {
        val (list, pkg) = key.removePrefix(APPS).split('.', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
            ?: return SettingsAddonResult(false)
        return when (list) {
            HIDDEN_APPS -> ok(refresh = true) {
                val now = HideRecentAppsSettings.packages(context)
                HideRecentAppsSettings.setPackages(context, if (on) now + pkg else now - pkg)
            }
            FLUID_APPS -> ok(refresh = true) {
                val now = FluidCloudMediaSettings.packages(context)
                FluidCloudMediaSettings.setPackages(context, if (on) now + pkg else now - pkg)
            }
            else -> SettingsAddonResult(false)
        }
    }

    /** CarrierNameSettingsGroup: switch, a text row per SIM (stock text dialog) and the reset row. */
    /** Rows of the app's OTA 카드 card; crop and restore only while an image is saved, like the app. */
    private fun otaArtwork(context: Context): List<SettingsAddonRow> {
        fun s(id: Int) = context.getString(id)
        val saved = OtaArtwork.parse(LspPreferenceStore.prefs(context).getString(OtaArtwork.KEY, null))
            ?.takeIf { OtaArtwork.file(context, it.id).isFile }
        val classic = LspConfig.isSettingsC15AboutLayoutEnabled(context)
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Artwork(OTA_ART_PICK, s(R.string.ota_art_choose), true, null,
            OtaCrop(), classic, s(R.string.ota_art_crop), s(R.string.ota_art_help), s(R.string.ota_art_error)))
        if (saved != null) {
            rows += SettingsAddonRow.Artwork(OTA_ART_CROP, s(R.string.ota_art_crop), false, OtaArtwork.uri(saved.id).toString(),
                saved.crop, classic, s(R.string.ota_art_crop), s(R.string.ota_art_help), s(R.string.ota_art_error))
            rows += SettingsAddonRow.Action(ACTION_OTA_ART_RESTORE, s(R.string.ota_art_restore), "")
        }
        AppLogStore.i(TAG, "OTA artwork rows: saved=${saved != null} classic=$classic")
        return rows
    }

    /**
     * Saves what the add-on's crop editor sends: a picked image (a descriptor Settings opened, else its content
     * URI) with its crop, or a new crop for the saved image. Same OtaArtwork.save as the app's editor.
     */
    fun artwork(context: Context, key: String, extras: Bundle?): SettingsAddonResult {
        val crop = OtaCrop((extras?.getFloat(C.CROP_X, .5f) ?: .5f).coerceIn(0f, 1f), (extras?.getFloat(C.CROP_Y, .5f) ?: .5f).coerceIn(0f, 1f),
            (extras?.getFloat(C.CROP_ZOOM, 1f) ?: 1f).coerceIn(1f, 4f))
        AppLogStore.i(TAG, "artwork $key crop=$crop")
        val error = context.getString(R.string.ota_art_error)
        return runCatching {
            val current = OtaArtwork.parse(LspPreferenceStore.prefs(context).getString(OtaArtwork.KEY, null))
            when (key) {
                OTA_ART_CROP -> OtaArtwork.save(context, null, requireNotNull(current), crop)
                OTA_ART_PICK -> {
                    @Suppress("DEPRECATION")
                    val descriptor = extras?.getParcelable<android.os.ParcelFileDescriptor>(C.IMAGE_FD)
                    val staged = if (descriptor != null) OtaArtwork.stage(context, android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor))
                    else OtaArtwork.stage(context, Uri.parse(requireNotNull(extras?.getString(C.IMAGE_URI))))
                    try { OtaArtwork.save(context, staged, current, crop) } finally { staged.delete() }
                }
                else -> return SettingsAddonResult(false)
            }
            SettingsAddonResult(true, refresh = true)
        }.getOrElse {
            AppLogStore.w(TAG, "artwork $key failed" + ": " + it)
            SettingsAddonResult(false, error, refresh = true)
        }
    }

    private fun carrierName(builder: PageBuilder) = with(builder) {
        val state = CarrierNameSettings.state(context)
        used += R.string.carrier_name_title
        rows += SettingsAddonRow.Switch(CARRIER_ENABLED, s(R.string.carrier_name_title), s(R.string.carrier_name_summary), state.enabled)
        if (!state.enabled) return@with
        listOf(0 to R.string.carrier_name_sim1, 1 to R.string.carrier_name_sim2).forEach { (slot, title) ->
            rows += SettingsAddonRow.Input(CARRIER_NAME + slot, s(title), state.name(slot).ifEmpty { s(R.string.carrier_name_original) },
                state.name(slot), s(R.string.carrier_name_original))
        }
        rows += SettingsAddonRow.Action(ACTION_CARRIER_RESET, s(R.string.carrier_name_reset), "")
    }

    /** SettingsColorPicker: system default, common colours, or a typed #AARRGGBB. */
    private fun colorRow(context: Context, key: String, title: Int, color: Long?, systemDefault: Boolean = true): SettingsAddonRow.Color {
        val value = color?.let { String.format("#%08X", it) }.orEmpty()
        val presets = listOf("#FFFFFFFF", "#FF000000", "#FF3478F6", "#FFFF453A", "#FF30D158", "#FFFFD60A", "#FFBF5AF2")
        val choices = (if (systemDefault) listOf(context.getString(R.string.custom_system_default) to "") else emptyList()) + presets.map { it to it } +
            (context.getString(R.string.settings_addon_color_custom) to C.COLOR_CUSTOM)
        return SettingsAddonRow.Color(key, context.getString(title),
            if (color == null) context.getString(R.string.feature_slider_current_default)
            else context.getString(R.string.feature_slider_current_value, value), value, choices)
    }

    /** Rows in an app page that open a further page (the arrow rows), by the page they sit on. */
    private fun subPages(context: Context, mode: FeaturePageMode): List<FeaturePageMode> = when (mode) {
        FeaturePageMode.Coui -> if (true)
            listOf(FeaturePageMode.SoftLightGlass) else emptyList()
        FeaturePageMode.SoftLightGlass -> listOf(FeaturePageMode.LiquidGlass)
        FeaturePageMode.SystemUiFluidCloud -> listOf(FeaturePageMode.SystemUiFluidCloudMediaBlacklist)
        FeaturePageMode.SystemUiStatusBarLayout -> listOf(FeaturePageMode.SystemUiIconOrder)
        FeaturePageMode.SystemUiNotificationCenter -> listOf(FeaturePageMode.NotificationRemoval)
        FeaturePageMode.DesktopRecent -> listOf(FeaturePageMode.DesktopHiddenApps)
        FeaturePageMode.GlobalLocalization -> listOf(FeaturePageMode.GlobalNetwork, FeaturePageMode.GlobalSpoofing)
        FeaturePageMode.Esim -> listOf(FeaturePageMode.EsimDiagnostics)
        else -> emptyList()
    }

    /** Names of the turned-on features, like the stock summaries under a jump row. */
    private fun pageSummary(context: Context, entries: List<EnabledFeatureCatalog.Entry>): String {
        val names = entries.map { context.getString(it.title) }.distinct()
        return names.take(2).joinToString(" · ") + if (names.size > 2) " · +${names.size - 2}" else ""
    }

    private fun mainModule(context: Context): List<SettingsAddonRow> = listOf(
        SettingsAddonRow.Category(context.getString(R.string.settings_addon_module)),
        SettingsAddonRow.Link(context.getString(R.string.settings_addon_open_app), context.getString(R.string.settings_addon_open_app_summary),
            appIntent(context)),
    )

    private fun appIntent(context: Context) = Intent.makeMainActivity(ComponentName(context.packageName, "${context.packageName}.MainActivity"))

    /** All options of one app feature page; pages with add-on editors use them for their extra settings. */
    private fun featurePage(context: Context, mode: FeaturePageMode): List<SettingsAddonRow> {
        val version = SystemAdaptationVersion.ColorOs17
        // Pages that are only a list of further pages in the app (시스템 런처, 시스템 UI, 설정 …) are the same list here.
        featureNavChildren(mode)?.let { children -> return children.map { navRow(context, it) } }
        structured(context, mode, version)?.let { rows ->
            val links = subPages(context, mode).filter { link -> rows.none { it is SettingsAddonRow.Page && it.target == C.PAGE_ENABLED_PREFIX + link.name } }
                .map { SettingsAddonRow.Page(C.PAGE_ENABLED_PREFIX + it.name, featurePageTitle(context, it), "") }
            return rows + links
        }
        val options = when (mode) {
            FeaturePageMode.SystemUiControlCenter -> pageOptions(context, mode, skip = setOf(R.string.control_centre_grid_title)) +
                qsCorners(context) + percentage(context, QS_PCT) + controlCentre(context)
            FeaturePageMode.SystemUiVolume -> pageOptions(context, mode) + percentage(context, SIDE_PCT)
            FeaturePageMode.DesktopRecent -> pageOptions(context, mode) + swipeTopWidth(context) + recentRadius(context)
            FeaturePageMode.DesktopLayout -> pageOptions(context, mode) + launcherGrid(context) + searchWidth(context) + dockCorners(context)
            FeaturePageMode.SystemUiNavigationBar -> pageOptions(context, mode) + navigationHandle(context)
            FeaturePageMode.SystemUiStatusBarSpeed -> pageOptions(context, mode) + networkSpeed(context)
            FeaturePageMode.Aod -> pageOptions(context, mode) + aodBrightness(context)
            FeaturePageMode.SystemUiBackGesture -> backGesture(context)
            FeaturePageMode.DesktopIosMotion -> iosMotion(context)
            FeaturePageMode.Keyboard -> pageOptions(context, mode) +
                if (true)
                    keyboardPictorial(context, KeyboardPictorialSettings.keyboard) else emptyList()
            FeaturePageMode.Pictorial -> pageOptions(context, mode) + keyboardPictorial(context, KeyboardPictorialSettings.pictorial)
            FeaturePageMode.Wallpapers -> pageOptions(context, mode) + wallpaperMotion(context)
            FeaturePageMode.SystemUiNative -> pageOptions(context, mode) + aospVolume(context)
            FeaturePageMode.SystemUiStatusBarPower -> pageOptions(context, mode, skip = setOf(R.string.power_indicator_title)) + powerIndicator(context)
            FeaturePageMode.SystemUiStatusBarLayout -> pageOptions(context, mode)
            FeaturePageMode.SettingsAppearance -> pageOptions(context, mode) + accountSize(context)
            FeaturePageMode.SystemUiBackGestureArea -> backGestureArea(context)
            FeaturePageMode.CorePatch -> corePatch(context)
            FeaturePageMode.DesktopIcons -> badges(context) + pageOptions(context, mode, skip = LauncherFeatureItems.badges.map { it.title }.toSet())
            FeaturePageMode.NotiPanel -> return notiPanel(context)
            else -> pageOptions(context, mode)
        }
        val links = subPages(context, mode).map { SettingsAddonRow.Page(C.PAGE_ENABLED_PREFIX + it.name, featurePageTitle(context, it), "") }
        val rows = options + systemCustomization(context, mode) + links
        // A page whose editor lives only in the app (lists, pickers) opens the app instead of showing nothing.
        val open = if (rows.none { it !is SettingsAddonRow.Category }) mainModule(context).drop(1) else emptyList()
        return rows + open
    }

    /** Every option of the page from the app's feature inventory, on or off, with its current state. */
    private fun pageOptions(context: Context, mode: FeaturePageMode, skip: Set<Int> = emptySet()): List<SettingsAddonRow> {
        val version = SystemAdaptationVersion.ColorOs17
        val entries = EnabledFeatureCatalog.entries.filter { it.page == mode && it.title !in skip }.distinctBy { it.title }
        if (entries.isEmpty()) return emptyList()
        val configured = runBlocking { EnabledFeatureCatalog.configured(context, entries.mapTo(mutableSetOf()) { it.title }) }
        val actions = EnabledFeatureActions()
        // The app titles the page in the bar only; the list starts with the rows, like here.
        return entries.map { entry ->
            val on = EnabledFeatureCatalog.isActive(entry.title, configured)
            entryRow(context, actions, entry, on, on || EnabledFeatureCatalog.dependenciesActive(entry.title, configured))
        }
    }

    private fun entryRow(context: Context, actions: EnabledFeatureActions, entry: EnabledFeatureCatalog.Entry,
                         on: Boolean, available: Boolean): SettingsAddonRow {
        val title = context.getString(entry.title)
        val detail = if (on) runCatching { EnabledFeatureCatalog.detail(context, entry.title) }.getOrDefault("") else ""
        directKey(entry.title)?.let { key -> return SettingsAddonRow.Switch(key, title, detail, on, available) }
        return if (actions.supports(entry.title)) {
            SettingsAddonRow.Switch(ENABLED + context.resources.getResourceEntryName(entry.title), title, detail, on, available)
        } else {
            // Features with their own editors or risk dialogs stay in the app; the row shows their state.
            val state = context.getString(if (on) R.string.np_state_on else R.string.np_state_off)
            SettingsAddonRow.Link(title, listOf(state, detail).filter { it.isNotBlank() }.joinToString(" · "), appIntent(context))
        }
    }

    /** Features with their own add-on writers (control centre grid, CorePatch, icon badges). */
    private fun directKey(title: Int): String? = when {
        title == R.string.control_centre_grid_title -> CC_ENABLED
        else -> CorePatchSettings.Option.entries.firstOrNull { it.title == title }?.let { CORE + it.key }
            ?: LauncherFeatureItems.badges.firstOrNull { it.title == title }?.let { BADGE + it.feature.name }
    }

    private fun setEnabledFeature(context: Context, key: String, value: Boolean): SettingsAddonResult {
        val name = key.removePrefix(ENABLED)
        val entry = EnabledFeatureCatalog.entries.firstOrNull { context.resources.getResourceEntryName(it.title) == name }
            ?: return SettingsAddonResult(false, refresh = true)
        val actions = EnabledFeatureActions()
        if (!actions.supports(entry.title)) return SettingsAddonResult(false, refresh = true)
        return ok(refresh = true) { runBlocking { actions.enqueue(context, entry, value).await() } }
    }

    private fun controlCentre(context: Context): List<SettingsAddonRow> {
        val rows = mutableListOf<SettingsAddonRow>(
            SettingsAddonRow.Category(context.getString(R.string.control_centre_grid_title)),
            SettingsAddonRow.Switch(CC_ENABLED, context.getString(R.string.control_centre_grid_title),
                context.getString(R.string.control_centre_grid_summary), ControlCentreGridSettings.enabled(context)),
            SettingsAddonRow.Switch(CC_TILE_NAMES, context.getString(R.string.control_centre_grid_tile_names_title),
                context.getString(R.string.control_centre_grid_tile_names_summary), ControlCentreGridSettings.tileNames(context)),
            SettingsAddonRow.Choice(CC_FOLDER_SIZE, context.getString(R.string.control_centre_grid_folder_tile_size_title),
                context.getString(R.string.control_centre_grid_folder_tile_size_summary),
                PanelSettings.FOLDER_TILE_SIZES.map { context.getString(folderTileSizeLabel(it)) },
                PanelSettings.FOLDER_TILE_SIZES, ControlCentreGridSettings.folderTileSize(context)),
            SettingsAddonRow.Switch(CC_LOCK_ACTIONS, context.getString(R.string.control_centre_grid_lock_screen_actions_title),
                context.getString(R.string.control_centre_grid_lock_screen_actions_summary), ControlCentreGridSettings.lockScreenActions(context)),
            SettingsAddonRow.Switch(CC_RAIL, context.getString(R.string.control_centre_grid_page_rail_title),
                context.getString(R.string.control_centre_grid_page_rail_summary), ControlCentreGridSettings.pageRail(context)),
        )
        if (ControlCentreGridSettings.pageRail(context)) {
            val labels = PanelSettings.RAIL_ICONS.map { context.getString(railIconLabel(it)) }
            ControlCentreGridSettings.pageRailIcons(context).forEachIndexed { page, icon ->
                val title = if (page == 0) context.getString(R.string.control_centre_grid_page_rail_icon_main)
                else context.getString(R.string.control_centre_grid_page_rail_icon_title, page)
                rows += SettingsAddonRow.Choice("$CC_RAIL_ICON$page", title, "", labels, PanelSettings.RAIL_ICONS, icon)
            }
        }
        return rows
    }

    // ---------- editors of the app's sub pages (same headings, ranges and reset values) ----------

    private fun currentValue(context: Context) = context.getString(R.string.feature_slider_current_value, "%1\$s")

    /** QsTileCornerSettingsPage: one slider per tile size and device card, -1 = system value. */
    private fun qsCorners(context: Context): List<SettingsAddonRow> {
        val state = QsTileCornerSettings.state(context)
        if (!state.enabled) return emptyList()
        fun slider(target: QsTileCornerSettings.Target) = SettingsAddonRow.Slider(QS_CORNER + target.key,
            when (target) {
                is QsTileCornerSettings.Size -> context.getString(R.string.qs_tile_corner_size_radius, target.label)
                is QsTileCornerSettings.DeviceCard -> context.getString(target.title, target.size.label)
            }, "", QsTileCornerRules.SYSTEM_DEFAULT, QsTileCornerRules.MAX_PERCENT, state.radius(target), "%",
            QsTileCornerRules.SYSTEM_DEFAULT, currentValue(context),
            QsTileCornerRules.SYSTEM_DEFAULT to context.getString(R.string.feature_slider_current_default))
        val oxygen = false
        val sizes = if (oxygen) listOf(QsTileCornerSettings.Size.OneXOne, QsTileCornerSettings.Size.TwoXOne) else QsTileCornerSettings.Size.entries
        return listOf(SettingsAddonRow.Category(context.getString(R.string.qs_tile_corner_radius))) + sizes.map(::slider) +
            if (oxygen) emptyList() else listOf(SettingsAddonRow.Category(context.getString(R.string.qs_corner_device_space))) +
                QsTileCornerSettings.DeviceCard.entries.map(::slider)
    }

    /** QsSliderPercentageSettingsPage for the control centre ([QS_PCT]) or the side volume bar ([SIDE_PCT]). */
    private fun percentage(context: Context, prefix: String): List<SettingsAddonRow> {
        val side = prefix == SIDE_PCT
        val state = if (side) SideVolumePercentageSettings.state(context) else QsSliderPercentageSettings.state(context)
        if (!state.enabled) return emptyList()
        return listOf(
            SettingsAddonRow.Category(context.getString(if (side) R.string.side_volume_percentage_title else R.string.qs_slider_percentage_title)),
            SettingsAddonRow.Slider(prefix + "size", context.getString(R.string.qs_slider_percentage_size), "",
                QsSliderPercentageRules.MIN_SIZE_SP, QsSliderPercentageRules.MAX_SIZE_SP, state.sizeSp, " sp",
                QsSliderPercentageRules.DEFAULT_SIZE_SP, currentValue(context)),
            // SettingsColorPicker → stock single-choice dialog with a typed-hex option.
            colorRow(context, prefix + "color", R.string.qs_slider_percentage_color, state.color),
            SettingsAddonRow.Slider(prefix + "offset", context.getString(R.string.qs_slider_percentage_offset), "",
                0, 100, state.offset, "%", QsSliderPercentageRules.DEFAULT_OFFSET, currentValue(context)),
        )
    }

    /** RecentTaskRadiusRow: 0–260 dp; the launcher's own radius counts as "system default" (-1). */
    private fun recentRadius(context: Context): List<SettingsAddonRow> {
        if (!LspConfig.isRecentTaskRadiusEnabled(context)) return emptyList()
        val preference = LspConfig.getRecentTaskRadiusDp(context)
        val system = systemRecentTaskRadiusDp(context)
        val shown = if (preference == FeatureSliderRules.SYSTEM_DEFAULT) system ?: FeatureSliderRules.RECENT_RADIUS_PREVIEW_DP else preference
        return listOf(
            SettingsAddonRow.Category(context.getString(R.string.feature_recent_task_radius_title)),
            SettingsAddonRow.Slider(RECENT_RADIUS, context.getString(R.string.feature_recent_task_radius_label), "", 0, 260, shown, "",
                system ?: shown, context.getString(R.string.feature_slider_current_dp),
                (system ?: -2) to context.getString(R.string.feature_slider_current_default)),
        )
    }

    private fun systemRecentTaskRadiusDp(context: Context): Int? = runCatching {
        val resources = context.packageManager.getResourcesForApplication(LAUNCHER)
        val density = resources.displayMetrics.density
        FeatureSliderRules.recentRadiusResourceNames.firstNotNullOfOrNull { name ->
            @Suppress("DiscouragedApi")
            val id = resources.getIdentifier(name, "dimen", LAUNCHER)
            if (id == 0 || density <= 0f) null
            else (resources.getDimension(id) / density).takeIf { it.isFinite() && it >= 0f }?.let { Math.round(it) }
        }
    }.getOrNull()

    /** LauncherSearchWidthRow for the active search bar style: 60–120 %, reset 100. */
    private fun searchWidth(context: Context): List<SettingsAddonRow> {
        val (key, title) = when (LspConfig.getLauncherSearchBarMode(context)) {
            LspConfig.LAUNCHER_SEARCH_BAR_MODE_CHINA -> LauncherSearchWidth.CHINA to R.string.launcher_search_width_china
            LspConfig.LAUNCHER_SEARCH_BAR_MODE_INTERNATIONAL -> LauncherSearchWidth.GOOGLE to R.string.launcher_search_width_google
            else -> return emptyList()
        }
        return listOf(SettingsAddonRow.Category(context.getString(R.string.feature_launcher_taskbar_search_box_title)),
            SettingsAddonRow.Slider(SEARCH_WIDTH + key, context.getString(title), "", LauncherSearchWidth.MIN, LauncherSearchWidth.MAX,
                LauncherSearchWidth.read(context, key), "%", LauncherSearchWidth.DEFAULT))
    }

    /** LauncherDockRows: corner style (system / follow icon / custom) and the custom radius 0–64 dp, reset 24. */
    private fun dockCorners(context: Context): List<SettingsAddonRow> {
        if (!LspConfig.isLauncherFeatureEnabled(context, LspConfig.LauncherFeature.Dock)) return emptyList()
        val state = LauncherDockCorners.read(context)
        val modes = listOf(LauncherDockCorners.SYSTEM to R.string.custom_system_default,
            LauncherDockCorners.ICON to R.string.launcher_dock_follow_icon_radius, LauncherDockCorners.CUSTOM to R.string.launcher_dock_custom_radius)
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Category(context.getString(R.string.launcher_dock_corners)),
            SettingsAddonRow.Choice(DOCK_MODE, context.getString(R.string.launcher_dock_corners), "", modes.map { context.getString(it.second) },
                modes.map { it.first.toString() }, state.mode.toString()))
        if (state.mode == LauncherDockCorners.CUSTOM) rows += SettingsAddonRow.Slider(DOCK_RADIUS,
            context.getString(R.string.launcher_dock_custom_radius), "", 0, LauncherDockCorners.MAX_DP, state.radiusDp, " dp", LauncherDockCorners.DEFAULT_DP)
        return rows
    }

    /** LauncherSwipeTopSettingsGroup: trigger width 50–100 %, reset 100. */
    private fun swipeTopWidth(context: Context): List<SettingsAddonRow> {
        if (!LauncherGestureSettings.top(context)) return emptyList()
        return listOf(SettingsAddonRow.Category(context.getString(R.string.launcher_swipe_gesture_group)),
            SettingsAddonRow.Slider(TOP_WIDTH, context.getString(R.string.launcher_float_trigger_width), "", 50, 100,
                LauncherGestureSettings.width(context), "%", 100))
    }

    /** LauncherGridSettingsGroup: columns 3–6 (reset 4) and rows 4–10 (reset 7). */
    private fun launcherGrid(context: Context): List<SettingsAddonRow> {
        val state = LauncherGridSettings.state(context)
        if (!state.enabled) return emptyList()
        return listOf(
            SettingsAddonRow.Category(context.getString(R.string.launcher_custom_grid_title)),
            SettingsAddonRow.Slider(GRID_COLUMNS, context.getString(R.string.launcher_custom_grid_columns), "",
                LauncherGridRules.MIN_COLUMNS, LauncherGridRules.MAX_COLUMNS, state.grid.columns, "", 4,
                context.getString(R.string.launcher_custom_grid_columns_value)),
            SettingsAddonRow.Slider(GRID_ROWS, context.getString(R.string.launcher_custom_grid_rows), "",
                LauncherGridRules.MIN_ROWS, LauncherGridRules.MAX_ROWS, state.grid.rows, "", 7,
                context.getString(R.string.launcher_custom_grid_rows_value)),
        )
    }

    /** NavigationBarFeaturesPage: handle length, thickness/bottom/radius and opacity; system values read from SystemUI. */
    private fun navigationHandle(context: Context): List<SettingsAddonRow> {
        if (!LspConfig.isNavigationHandleCustomLengthEnabled(context)) return emptyList()
        fun default(text: String) = context.getString(R.string.feature_slider_default_with_value, text)
        val systemLength = systemHandleLengthDp(context)
        val length = LspConfig.getNavigationHandleLengthDp(context)
        val shownLength = if (length == ImmersiveNavigationRules.SYSTEM_DEFAULT || length == systemLength)
            systemLength ?: ImmersiveNavigationRules.DEFAULT_LENGTH_DP else length
        val rows = mutableListOf<SettingsAddonRow>(
            SettingsAddonRow.Category(context.getString(R.string.feature_navigation_handle_length_title)),
            SettingsAddonRow.Slider(NAV_LENGTH, context.getString(R.string.feature_navigation_handle_length_label), "",
                ImmersiveNavigationRules.MIN_LENGTH_DP, ImmersiveNavigationRules.MAX_LENGTH_DP, shownLength, "dp",
                systemLength ?: ImmersiveNavigationRules.DEFAULT_LENGTH_DP, null,
                systemLength?.let { it to default("${it}dp") }),
        )
        ImmersiveNavigationRules.Geometry.entries.forEach { field ->
            val system = systemDimenDp(context, field.resource)
            val value = field.normalize(LspPreferenceStore.readInt(context, field.key, ImmersiveNavigationRules.SYSTEM_DEFAULT))
            val shown = (if (value >= 0) value else system ?: field.range.first).coerceIn(field.range)
            rows += SettingsAddonRow.Slider(NAV_GEOMETRY + field.key, context.getString(when (field) {
                ImmersiveNavigationRules.Geometry.Height -> R.string.nav_geometry_thickness
                ImmersiveNavigationRules.Geometry.Bottom -> R.string.nav_geometry_bottom
                ImmersiveNavigationRules.Geometry.Radius -> R.string.nav_geometry_radius
            }), "", field.range.first, field.range.last, shown, "dp", system ?: field.range.first, null,
                if (value < 0 && system != null) system to default("${system}dp") else null)
        }
        val opacity = ImmersiveNavigationRules.opacityPreferenceFromSlider(LspConfig.getNavigationHandleOpacity(context))
        val shownOpacity = if (opacity == ImmersiveNavigationRules.SYSTEM_DEFAULT) ImmersiveNavigationRules.MAX_OPACITY_PERCENT else opacity
        rows += SettingsAddonRow.Slider(NAV_OPACITY, context.getString(R.string.feature_navigation_handle_opacity_label), "",
            ImmersiveNavigationRules.MIN_OPACITY_PERCENT, ImmersiveNavigationRules.MAX_OPACITY_PERCENT, shownOpacity, "%",
            ImmersiveNavigationRules.MAX_OPACITY_PERCENT, null,
            ImmersiveNavigationRules.MAX_OPACITY_PERCENT to default("${ImmersiveNavigationRules.MAX_OPACITY_PERCENT}%"))
        return rows
    }

    /** PowerIndicatorSettingsGroup: every row of the app group, in the same order. */
    private fun powerIndicator(context: Context): List<SettingsAddonRow> {
        val state = PowerIndicatorSettings.state(context)
        fun s(id: Int) = context.getString(id)
        fun choice(key: String, title: Int, summary: String, options: List<Pair<Int, String>>, selected: Int) =
            SettingsAddonRow.Choice(POWER + key, s(title), summary, options.map { it.second }, options.map { it.first.toString() }, selected.toString())
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Category(s(R.string.power_indicator_title)),
            SettingsAddonRow.Switch(POWER + "enabled", s(R.string.power_indicator_title), s(R.string.power_indicator_summary), state.enabled))
        if (!state.enabled) return rows
        rows += SettingsAddonRow.Slider(POWER + "interval", s(R.string.power_indicator_interval), "", 500, 10000, state.interval, " s", 2000,
            step = 500, divisor = 1000)
        rows += choice("decimals", R.string.power_indicator_precision, "", listOf(0 to "0 W", 1 to "0.0 W", 2 to "0.00 W"), state.decimals)
        rows += choice("scale", R.string.power_indicator_scale, s(R.string.power_indicator_scale_notice), listOf(
            0 to s(R.string.power_indicator_scale_original), 1 to s(R.string.power_indicator_scale_double), 2 to s(R.string.power_indicator_scale_half)),
            state.scale)
        rows += choice("source", R.string.power_indicator_source, s(R.string.power_indicator_source_notice), listOf(
            PowerIndicatorSettings.SOURCE_ANDROID_UA to s(R.string.power_indicator_source_api),
            PowerIndicatorSettings.SOURCE_ANDROID_MA to s(R.string.power_indicator_source_api_ma),
            PowerIndicatorSettings.SOURCE_SYSFS_MA to s(R.string.power_indicator_source_ma),
            PowerIndicatorSettings.SOURCE_SYSFS_UA to s(R.string.power_indicator_source_ua)), state.source)
        rows += SettingsAddonRow.Switch(POWER + "hide_charging", s(R.string.power_indicator_hide_charging),
            s(R.string.power_indicator_charging_notice), state.hideCharging)
        rows += SettingsAddonRow.Switch(POWER + "only_charging", s(R.string.power_indicator_only_charging), "", state.onlyCharging)
        rows += SettingsAddonRow.Slider(POWER + "font", s(R.string.power_indicator_font), "", 8, 16, state.fontSize, " sp", 10)
        rows += SettingsAddonRow.Switch(POWER + "follow_font_weight", s(R.string.power_indicator_follow_font_weight), "", state.followFontWeight)
        rows += SettingsAddonRow.Switch(POWER + "hide_discharge_sign", s(R.string.power_indicator_hide_discharge_sign), "", state.hideDischargeSign)
        rows += SettingsAddonRow.Switch(POWER + "show_temperature", s(R.string.power_indicator_temperature),
            s(R.string.power_indicator_temperature_summary), state.showTemperature)
        if (state.showTemperature) rows += choice("temperature_unit", R.string.power_indicator_temperature_unit, "", listOf(
            0 to s(R.string.power_indicator_temperature_celsius), 1 to s(R.string.power_indicator_temperature_fahrenheit)), state.temperatureUnit)
        return rows
    }

    /** SystemCustomizationRows sliders (folder layout, icon sizes, clear button, volume steps) of features on this page. */
    private fun systemCustomization(context: Context, mode: FeaturePageMode): List<SettingsAddonRow> {
        val rows = mutableListOf<SettingsAddonRow>()
        Custom.Feature.entries.filter { systemCustomizationDefinition(it).page == mode && Custom.enabled(context, it) }.forEach { feature ->
            val values = when (feature) {
                Custom.Feature.FolderLayout -> listOf(Custom.folderColumns to R.string.custom_folder_columns, Custom.folderRows to R.string.custom_folder_rows)
                Custom.Feature.DesktopIconSize -> listOf(Custom.iconAdjustment to R.string.custom_icon_size)
                Custom.Feature.FolderIconSize -> listOf(Custom.folderIconPercent to R.string.launcher_folder_icon_size)
                Custom.Feature.NotificationClearSize -> listOf(Custom.clearPercent to R.string.custom_clear_size)
                Custom.Feature.VolumeSteps -> listOf(Custom.mediaSteps to R.string.custom_volume_media, Custom.ringSteps to R.string.custom_volume_ring,
                    Custom.notificationSteps to R.string.custom_volume_notification, Custom.alarmSteps to R.string.custom_volume_alarm,
                    Custom.callSteps to R.string.custom_volume_call)
                else -> emptyList()
            }
            if (values.isEmpty()) return@forEach
            val state = Custom.state(context, feature, values.map { it.first })
            rows += SettingsAddonRow.Category(context.getString(systemCustomizationDefinition(feature).title))
            values.forEach { (number, title) ->
                // The app's label for every position, e.g. "12 (106%)" for icon size and "시스템 기본값" for 0 steps.
                val labels = (number.min..number.max).map { v -> when {
                    number == Custom.iconAdjustment -> "$v (${Math.round(SystemCustomizationRules.iconScale(v) * 100)}%)"
                    number == Custom.folderIconPercent || number == Custom.clearPercent -> "$v%"
                    feature == Custom.Feature.VolumeSteps && v == 0 -> context.getString(R.string.custom_system_default)
                    else -> v.toString()
                } }
                rows += SettingsAddonRow.Slider(CUSTOM_NUMBER + number.key, context.getString(title), "", number.min, number.max,
                    state.values.getValue(number.key), "", number.default, labels = labels)
            }
        }
        return rows
    }

    /** LauncherIosMotionPage: every switch and slider, shown and enabled under the same conditions. */
    private fun iosMotion(context: Context): List<SettingsAddonRow> {
        val state = Motion.state(context)
        val enabled = state.enabled(Motion.ENABLED)
        val genie = state.enabled(Motion.GENIE)
        fun s(id: Int) = context.getString(id)
        fun switch(key: String, title: Int, summary: Int = 0) = SettingsAddonRow.Switch(IOS + key, s(title),
            if (summary == 0) "" else s(summary), state.enabled(key), key == Motion.ENABLED || enabled)
        fun slider(number: Motion.Number, title: Int) = SettingsAddonRow.Slider(IOS + number.key, s(title), "", number.min, number.max,
            state.value(number), "%", number.default, enabled = enabled)
        val rows = mutableListOf<SettingsAddonRow>(switch(Motion.ENABLED, R.string.launcher_ios_motion_enable, R.string.launcher_ios_motion_summary),
            SettingsAddonRow.Category(s(R.string.launcher_ios_shape_group)),
            switch(Motion.GENIE, R.string.launcher_ios_genie, R.string.launcher_ios_genie_summary))
        if (enabled && genie) rows += listOf(switch(Motion.OPENING_APPS, R.string.launcher_ios_opening_apps),
            switch(Motion.CLOSING_APPS, R.string.launcher_ios_closing_apps))
        if (enabled && genie && (state.enabled(Motion.OPENING_APPS) || state.enabled(Motion.CLOSING_APPS)))
            rows += slider(Motion.bend, R.string.launcher_ios_bend)
        if (enabled) rows += switch(Motion.DROPLET_CORNERS, R.string.launcher_ios_droplet_corners, R.string.launcher_ios_droplet_corners_summary)
        rows += listOf(SettingsAddonRow.Category(s(R.string.launcher_ios_motion_apps)),
            slider(Motion.openSpeed, R.string.launcher_ios_open_speed), slider(Motion.closeSpeed, R.string.launcher_ios_close_speed),
            switch(Motion.BOUNCE, R.string.launcher_ios_bounce, R.string.launcher_ios_bounce_summary))
        if (enabled && state.enabled(Motion.BOUNCE)) rows += slider(Motion.bounce, R.string.launcher_ios_bounce_strength)
        rows += listOf(SettingsAddonRow.Category(s(R.string.launcher_ios_timing_group)), slider(Motion.slow, R.string.launcher_ios_slow_motion))
        return rows
    }

    /** KeyboardPictorialOptions: one switch per option, plus its value slider (heading "", value+unit) while it is on. */
    private fun keyboardPictorial(context: Context, options: List<CustomOption>): List<SettingsAddonRow> {
        val prefs = LspPreferenceStore.prefs(context)
        val rows = mutableListOf<SettingsAddonRow>()
        options.groupBy { it.group }.forEach { (group, items) ->
            val title = when (group) {
                "配色" -> R.string.keyboard_colors_group
                "材质" -> R.string.keyboard_material_group
                "工具栏" -> R.string.keyboard_toolbar_group
                "按键" -> R.string.keyboard_keys_group
                "角标" -> R.string.keyboard_secondary_labels_group
                "壁纸下载" -> R.string.pictorial_download_group
                "轮播壁纸" -> R.string.pictorial_rotation_group
                else -> return@forEach
            }
            rows += SettingsAddonRow.Category(context.getString(title))
            items.forEach { option ->
                val on = prefs.getBoolean(option.key, false)
                rows += SettingsAddonRow.Switch(KP + option.key, context.getString(option.title),
                    if (option.summary == 0) "" else context.getString(option.summary), on, true)
                if (on && option.max > option.min) rows += SettingsAddonRow.Slider(KP + option.key + "_value", "", "",
                    option.min, option.max, prefs.getInt("${option.key}_value", option.default).coerceIn(option.min, option.max),
                    option.unit, option.default)
            }
        }
        return rows
    }

    /** WallpaperMotionGroup: tilt sensitivity 50–200 %, step 5, reset 100. */
    private fun wallpaperMotion(context: Context): List<SettingsAddonRow> {
        if (!WallpaperMotionSettings.enabled(context)) return emptyList()
        return listOf(SettingsAddonRow.Category(context.getString(R.string.wallpaper_motion_title)),
            SettingsAddonRow.Slider(WALLPAPER_MOTION, context.getString(R.string.wallpaper_motion_amount), "", 50, 200,
                WallpaperMotionSettings.amount(context), "%", 100, step = 5))
    }

    /** AospVolumeSettingsRow: panel scale 50–150 %, step 5, reset 100. */
    private fun aospVolume(context: Context): List<SettingsAddonRow> {
        if (!AospVolumeSettings.enabled(context)) return emptyList()
        return listOf(SettingsAddonRow.Category(context.getString(R.string.feature_aosp_volume_title)),
            SettingsAddonRow.Slider(AOSP_VOLUME, context.getString(R.string.feature_aosp_volume_scale), "", 50, 150,
                AospVolumeSettings.scale(context), "", 100, context.getString(R.string.feature_aosp_volume_scale_value), step = 5))
    }

    private fun setPower(context: Context, field: String, value: Any?): SettingsAddonResult {
        val state = PowerIndicatorSettings.state(context)
        val b = value as? Boolean
        val i = (value as? Int) ?: (value as? String)?.toIntOrNull()
        val next = when (field) {
            "enabled" -> state.copy(enabled = b ?: return SettingsAddonResult(false))
            "interval" -> state.copy(interval = i ?: return SettingsAddonResult(false))
            "decimals" -> state.copy(decimals = i ?: return SettingsAddonResult(false))
            "scale" -> state.copy(scale = i ?: return SettingsAddonResult(false))
            "source" -> state.copy(source = i ?: return SettingsAddonResult(false))
            // The two charging switches exclude each other, as on the app page.
            "hide_charging" -> (b ?: return SettingsAddonResult(false)).let { state.copy(hideCharging = it, onlyCharging = if (it) false else state.onlyCharging) }
            "only_charging" -> (b ?: return SettingsAddonResult(false)).let { state.copy(onlyCharging = it, hideCharging = if (it) false else state.hideCharging) }
            "font" -> state.copy(fontSize = i ?: return SettingsAddonResult(false))
            "follow_font_weight" -> state.copy(followFontWeight = b ?: return SettingsAddonResult(false))
            "hide_discharge_sign" -> state.copy(hideDischargeSign = b ?: return SettingsAddonResult(false))
            "show_temperature" -> state.copy(showTemperature = b ?: return SettingsAddonResult(false))
            "temperature_unit" -> state.copy(temperatureUnit = i ?: return SettingsAddonResult(false))
            else -> return SettingsAddonResult(false)
        }
        return ok(refresh = b != null || value is String) { PowerIndicatorSettings.save(context, next) }
    }

    /** Settings appearance: account card size 60–150 %, step 5, reset 100. */
    private fun accountSize(context: Context): List<SettingsAddonRow> {
        val state = SettingsAppearanceSettings.state(context)
        if (!state.accountSize) return emptyList()
        return listOf(SettingsAddonRow.Category(context.getString(R.string.settings_account_size_title)),
            SettingsAddonRow.Slider(ACCOUNT_PERCENT, context.getString(R.string.settings_account_size_percent), "",
                SettingsAppearanceSettings.MIN_PERCENT, SettingsAppearanceSettings.MAX_PERCENT, state.accountPercent, "%",
                SettingsAppearanceSettings.DEFAULT_PERCENT, step = 5))
    }

    /** BackGestureFeaturesPage (main part): indicator, feedback and animation choices, then the area page. */
    private fun backGesture(context: Context): List<SettingsAddonRow> {
        val state = BackGestureSettings.state(context)
        val styles = true
        fun s(id: Int) = context.getString(id)
        fun choice(key: String, title: Int, labels: List<String>, selected: Int) =
            SettingsAddonRow.Choice(BACK + key, s(title), "", labels, labels.indices.map { it.toString() }, selected.toString())
        val rows = mutableListOf<SettingsAddonRow>()
        if (styles) rows += listOf(SettingsAddonRow.Category(s(R.string.back_gesture_indicator_group)),
            choice(BackGestureSettings.STYLE, R.string.back_gesture_style, listOf("AOSP", "ColorOS"), state.selectedStyle))
        rows += listOf(SettingsAddonRow.Category(s(R.string.back_gesture_feedback_group)),
            choice(BackGestureSettings.HAPTICS, R.string.back_gesture_haptics, listOf("AOSP", "ColorOS"), state.selectedHaptics),
            SettingsAddonRow.Switch(BACK + BackGestureSettings.RELEASE, s(R.string.back_gesture_release), s(R.string.back_gesture_release_summary), state.release))
        if (styles) rows += listOf(SettingsAddonRow.Category(s(R.string.back_gesture_animation_group)),
            choice(BackGestureSettings.PREDICTIVE, R.string.back_gesture_predictive_style, listOf("ColorOS", "AOSP"), state.predictive))
        rows += listOf(SettingsAddonRow.Category(s(R.string.back_gesture_area_group)),
            SettingsAddonRow.Page(C.PAGE_ENABLED_PREFIX + FeaturePageMode.SystemUiBackGestureArea.name, s(R.string.back_gesture_area),
                s(R.string.back_gesture_area_summary)))
        return rows
    }

    /** BackGestureFeaturesPage (area page): custom area switch, then height/position per side (reset 100 / 50). */
    private fun backGestureArea(context: Context): List<SettingsAddonRow> {
        val state = BackGestureSettings.state(context)
        fun s(id: Int) = context.getString(id)
        val rows = mutableListOf<SettingsAddonRow>(SettingsAddonRow.Switch(BACK + BackGestureSettings.AREA,
            s(R.string.back_gesture_area_custom), s(R.string.back_gesture_area_custom_summary), state.area))
        if (state.area) listOf(true, false).forEach { left ->
            rows += SettingsAddonRow.Category(s(if (left) R.string.back_gesture_left else R.string.back_gesture_right))
            rows += SettingsAddonRow.Slider(BACK + if (left) BackGestureSettings.LEFT_HEIGHT else BackGestureSettings.RIGHT_HEIGHT,
                s(R.string.back_gesture_area_height), "", 0, 100, if (left) state.leftHeight else state.rightHeight, "%", 100)
            rows += SettingsAddonRow.Slider(BACK + if (left) BackGestureSettings.LEFT_POSITION else BackGestureSettings.RIGHT_POSITION,
                s(R.string.back_gesture_area_position), "", 0, 100, if (left) state.leftPosition else state.rightPosition, "%", 50)
        }
        return rows
    }

    /** AodFeaturesPage: start brightness (dark/bright, 0–255) and running multiplier (1–3 ×0.1); reset = system. */
    private fun aodBrightness(context: Context): List<SettingsAddonRow> {
        if (!LspConfig.isAodEnhanceEnabled(context)) return emptyList()
        val defaultLabel = context.getString(R.string.feature_slider_current_default)
        val current = currentValue(context)
        fun brightness(key: String, title: Int, value: Int, preview: Int) = SettingsAddonRow.Slider(key, context.getString(title), "",
            0, 255, if (value == FeatureSliderRules.SYSTEM_DEFAULT) preview else value, "", preview, current,
            if (value == FeatureSliderRules.SYSTEM_DEFAULT) preview to defaultLabel else null, reset = FeatureSliderRules.SYSTEM_DEFAULT)
        val multiplier = FeatureSliderRules.normalizeMultiplier(LspConfig.getAodRunningBrightnessMultiplier(context))
        val tenths = if (multiplier == FeatureSliderRules.SYSTEM_DEFAULT_MULTIPLIER) 10 else Math.round(multiplier * 10)
        return listOf(
            SettingsAddonRow.Category(context.getString(R.string.feature_aod_enhance_toggle_title)),
            brightness(AOD_DARK, R.string.feature_aod_dark_brightness_label, LspConfig.getAodInitDarkBrightness(context),
                FeatureSliderRules.DARK_BRIGHTNESS_PREVIEW),
            brightness(AOD_BRIGHT, R.string.feature_aod_bright_brightness_label, LspConfig.getAodInitBrightBrightness(context),
                FeatureSliderRules.BRIGHT_BRIGHTNESS_PREVIEW),
            // 1.0× is the system value itself, so it always reads as "system default".
            SettingsAddonRow.Slider(AOD_MULTIPLIER, context.getString(R.string.feature_aod_multiplier_label), "", 10, 30, tenths, "",
                10, current, 10 to defaultLabel, divisor = 10, trim = true),
        )
    }

    /** NetworkSpeedSettingsGroup sliders, each shown while its switch is on. */
    private fun networkSpeed(context: Context): List<SettingsAddonRow> {
        val state = NetworkSpeedSettings.state(context)
        val rows = mutableListOf<SettingsAddonRow>()
        if (state.customRefresh) rows += SettingsAddonRow.Slider(SPEED + "interval", context.getString(R.string.network_speed_interval), "",
            500, 10000, state.intervalMs, " s", 1000, step = 500, divisor = 1000)
        if (state.hideLowSpeed) rows += SettingsAddonRow.Slider(SPEED + "threshold", context.getString(R.string.network_speed_low_speed_threshold), "",
            NetworkSpeedSettings.MIN_THRESHOLD_KBPS, NetworkSpeedSettings.MAX_THRESHOLD_KBPS, state.lowSpeedThresholdKbps, " KB/s",
            NetworkSpeedSettings.DEFAULT_THRESHOLD_KBPS)
        if (state.customFontSize) rows += SettingsAddonRow.Slider(SPEED + "font", context.getString(R.string.network_speed_font_size), "",
            2, 14, state.fontSizeDp, " dp", 9)
        return if (rows.isEmpty()) rows else listOf(SettingsAddonRow.Category(context.getString(R.string.network_speed_title))) + rows
    }

    private fun systemHandleLengthDp(context: Context): Int? = runCatching {
        val resources = context.packageManager.getResourcesForApplication(SYSTEMUI)
        val landscape = context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        @Suppress("DiscouragedApi")
        val id = resources.getIdentifier(if (landscape) "navigation_gesture_view_landscape_width" else "navigation_gesture_view_width", "dimen", "oplus")
            .takeIf { it != 0 } ?: resources.getIdentifier("navigation_home_handle_width", "dimen", SYSTEMUI)
        val density = resources.displayMetrics.density
        if (id == 0 || density <= 0f) null
        else (resources.getDimension(id) / density).takeIf { it.isFinite() && it > 0f }?.let { Math.round(it) }
    }.getOrNull()

    private fun systemDimenDp(context: Context, name: String): Int? = runCatching {
        val resources = context.packageManager.getResourcesForApplication(SYSTEMUI)
        @Suppress("DiscouragedApi")
        val id = resources.getIdentifier(name, "dimen", SYSTEMUI)
        if (id == 0) null else Math.round(resources.getDimension(id) / resources.displayMetrics.density)
    }.getOrNull()

    private fun setPercentageColor(context: Context, key: String, value: String): SettingsAddonResult {
        val color = if (value.isEmpty()) null
            else runCatching { android.graphics.Color.parseColor(value).toLong() and 0xFFFFFFFFL }.getOrNull() ?: return SettingsAddonResult(false)
        return if (key.startsWith(SIDE_PCT)) ok(refresh = true) {
            SideVolumePercentageSettings.save(context, SideVolumePercentageSettings.COLOR, SideVolumePercentageSettings.state(context).copy(color = color))
        } else ok(refresh = true) {
            QsSliderPercentageSettings.save(context, QsSliderPercentageSettings.COLOR, QsSliderPercentageSettings.state(context).copy(color = color))
        }
    }

    private fun setPercentage(context: Context, key: String, value: Int): SettingsAddonResult {
        val side = key.startsWith(SIDE_PCT)
        val field = key.substringAfter('.')
        val state = if (side) SideVolumePercentageSettings.state(context) else QsSliderPercentageSettings.state(context)
        val (prefKey, next) = when (field) {
            "size" -> (if (side) SideVolumePercentageSettings.SIZE else QsSliderPercentageSettings.SIZE) to state.copy(sizeSp = value)
            "offset" -> (if (side) SideVolumePercentageSettings.OFFSET else QsSliderPercentageSettings.OFFSET) to state.copy(offset = value)
            else -> return SettingsAddonResult(false)
        }
        return ok { if (side) SideVolumePercentageSettings.save(context, prefKey, next) else QsSliderPercentageSettings.save(context, prefKey, next) }
    }

    private fun corePatch(context: Context): List<SettingsAddonRow> {
        return listOf(SettingsAddonRow.Category("CorePatch N")) +
            CorePatchSettings.Option.entries.map { option ->
                SettingsAddonRow.Switch(CORE + option.key, context.getString(option.title), context.getString(option.summary),
                    CorePatchSettings.enabled(context, option))
            }
    }

    private fun badgeItems(context: Context) = LauncherFeatureItems.badges.filter {
        true
    }

    private fun badges(context: Context): List<SettingsAddonRow> =
        listOf(SettingsAddonRow.Category(context.getString(R.string.launcher_group_badges))) +
            badgeItems(context).map { item ->
                SettingsAddonRow.Switch(BADGE + item.feature.name, context.getString(item.title),
                    if (item.summary != 0) context.getString(item.summary) else "",
                    LspConfig.isLauncherFeatureEnabled(context, item.feature))
            }

    private fun notiPanel(context: Context): List<SettingsAddonRow> {
        val overlayOk = Settings.canDrawOverlays(context)
        val listenerOk = NotiListenerService.hasAccess(context)
        val a11yOk = A11yService.isEnabledInSettings(context)
        val buttonMode = Prefs.buttonMode(context)
        val sysBlur = Prefs.sysBlur(context)
        fun s(id: Int) = context.getString(id)
        fun switch(key: String, title: Int, sub: Int?, enabled: Boolean = true) = SettingsAddonRow.Switch(NP + key, s(title), sub?.let(::s).orEmpty(),
            Prefs.get(context).getBoolean(key, npBooleans.getValue(key)), enabled)
        // Same heading, value text and reset default as NotiPanelSlider on the app page ("진하기", "위치 · 화면 위에서부터").
        fun slider(spec: NpSlider) = SettingsAddonRow.Slider(NP + spec.key, s(spec.title) + (spec.sub?.let { " · " + s(it) } ?: ""), "",
            spec.min, spec.max, Prefs.get(context).getInt(spec.key, defaultOf(spec.key)).coerceIn(spec.min, spec.max),
            spec.unit, defaultOf(spec.key))
        val pkg = Uri.parse("package:${context.packageName}")
        val blurText = when {
            Build.VERSION.SDK_INT < 31 -> s(R.string.np_blur_old)
            context.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled != true -> s(R.string.np_blur_off)
            else -> s(R.string.np_blur_ok)
        }
        return listOf(
            SettingsAddonRow.Category(s(R.string.np_app_name)),
            SettingsAddonRow.Switch(NP_ENABLED, s(R.string.np_set_enable), "", Prefs.enabled(context) && overlayOk),
            SettingsAddonRow.Action(ACTION_NP_TEST, s(R.string.np_set_show5), s(R.string.np_set_show5_sub)),
            SettingsAddonRow.Category(s(R.string.np_sec_perm)),
            SettingsAddonRow.Link(s(R.string.np_perm_overlay), s(if (overlayOk) R.string.np_allowed else R.string.np_need_allow),
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)),
            SettingsAddonRow.Link(s(R.string.np_perm_listener), s(if (listenerOk) R.string.np_allowed else R.string.np_need_allow),
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)),
            SettingsAddonRow.Link(s(R.string.np_perm_a11y), s(R.string.np_perm_a11y_sub) + " · " + s(if (a11yOk) R.string.np_state_on else R.string.np_state_off),
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)),
            SettingsAddonRow.Action(ACTION_NP_FIX, s(R.string.np_perm_fix), s(R.string.np_perm_fix_sub)),
            SettingsAddonRow.Category(s(R.string.np_sec_look)),
            SettingsAddonRow.Choice(NP_MODE, s(R.string.np_sec_look),
                s(if (buttonMode) R.string.np_mode_button_info else R.string.np_mode_bar_info),
                listOf(s(R.string.np_mode_bar), s(R.string.np_mode_button)), listOf("bar", "button"), if (buttonMode) "button" else "bar"),
            switch(Prefs.KEY_SIDE_LEFT, R.string.np_set_left, null, enabled = !buttonMode),
            SettingsAddonRow.Category(s(R.string.np_sec_display)),
            SettingsAddonRow.Choice(NP_SHOW, s(R.string.np_sec_display), s(R.string.np_footer_noti_only),
                listOf(s(R.string.np_show_always), s(R.string.np_show_noti_only)), listOf("always", "noti_only"),
                if (Prefs.showNotiOnly(context)) "noti_only" else "always"),
            SettingsAddonRow.Category(s(R.string.np_sec_sidebar)),
            switch(Prefs.KEY_AUTO_TONE, R.string.np_auto_tone, R.string.np_auto_tone_sub),
        ) + sidebarSliders.map(::slider) + listOf(
            SettingsAddonRow.Category(s(R.string.np_sec_panel)),
            switch(Prefs.KEY_STACK, R.string.np_stack, R.string.np_stack_sub),
            switch(Prefs.KEY_HIDE_ONGOING, R.string.np_hide_ongoing, R.string.np_hide_ongoing_sub),
            SettingsAddonRow.Category(s(R.string.np_sec_blur)),
            SettingsAddonRow.Switch(NP + Prefs.KEY_SYS_BLUR, s(R.string.np_sys_blur), s(R.string.np_sys_blur_sub), sysBlur),
            SettingsAddonRow.Switch(NP + Prefs.KEY_PANEL_SHOT, s(R.string.np_panel_shot), s(R.string.np_panel_shot_sub),
                Prefs.panelShot(context) && !sysBlur),
        ) + blurSliders.map(::slider) + listOf(
            SettingsAddonRow.Category(s(R.string.np_sec_status)),
            SettingsAddonRow.Info(blurText, A11yService.status(context)),
            SettingsAddonRow.Info("", s(R.string.np_footer_howto)),
        )
    }

    private fun defaultOf(key: String): Int = when (key) {
        Prefs.KEY_OPACITY -> 100
        Prefs.KEY_BAR_POS -> 73
        Prefs.KEY_BAR_LEN -> 10
        Prefs.KEY_BAR_W -> 5
        Prefs.KEY_CARD -> 0
        Prefs.KEY_BLUR -> 80
        Prefs.KEY_CLEAR -> 45
        else -> 0
    }

    // ---------- writes ----------

    fun set(context: Context, key: String, value: Any?): SettingsAddonResult {
        AppLogStore.i(TAG, "set $key=$value")
        return when {
            key == CC_ENABLED -> ok(refresh = true) { ControlCentreGridSettings.set(context, value as Boolean) }
            key == CC_TILE_NAMES -> ok { ControlCentreGridSettings.setTileNames(context, value as Boolean) }
            key == CC_FOLDER_SIZE -> ok { ControlCentreGridSettings.setFolderTileSize(context, value as String) }
            key == CC_LOCK_ACTIONS -> ok { ControlCentreGridSettings.setLockScreenActions(context, value as Boolean) }
            key == CC_RAIL -> ok(refresh = true) { ControlCentreGridSettings.setPageRail(context, value as Boolean) }
            key.startsWith(CC_RAIL_ICON) -> {
                val page = key.removePrefix(CC_RAIL_ICON).toIntOrNull()
                val icon = value as? String
                val icons = ControlCentreGridSettings.pageRailIcons(context).toMutableList()
                if (page == null || page !in icons.indices || icon !in PanelSettings.RAIL_ICONS) SettingsAddonResult(false)
                else ok { ControlCentreGridSettings.setPageRailIcons(context, icons.also { it[page] = icon!! }) }
            }
            key.startsWith(CORE) -> {
                val option = CorePatchSettings.Option.entries.firstOrNull { CORE + it.key == key }
                    ?: return SettingsAddonResult(false)
                ok(refresh = true) { CorePatchSettings.set(context, option, value as Boolean) }
            }
            key.startsWith(BADGE) -> {
                val item = badgeItems(context).firstOrNull { BADGE + it.feature.name == key } ?: return SettingsAddonResult(false)
                ok(refresh = true) { LspConfig.setLauncherFeatureEnabled(context, item.feature, value as Boolean) }
            }
            key.startsWith(ENABLED) -> setEnabledFeature(context, key, value as Boolean)
            key.startsWith(QS_CORNER) -> {
                val target = (QsTileCornerSettings.Size.entries + QsTileCornerSettings.DeviceCard.entries)
                    .firstOrNull { QS_CORNER + it.key == key } ?: return SettingsAddonResult(false)
                ok { QsTileCornerSettings.setRadius(context, target, value as Int) }
            }
            key.startsWith(QS_PCT) || key.startsWith(SIDE_PCT) -> setPercentage(context, key, value as Int)
            key == RECENT_RADIUS -> ok {
                LspConfig.setRecentTaskRadiusDp(context, FeatureSliderRules.radiusFromSlider(value as Int, systemRecentTaskRadiusDp(context)))
            }
            key == NAV_LENGTH -> ok(refresh = true) {
                LspConfig.setNavigationHandleLengthDp(context, ImmersiveNavigationRules.lengthPreferenceFromSlider(value as Int, systemHandleLengthDp(context)))
            }
            key == NAV_OPACITY -> ok(refresh = true) {
                LspConfig.setNavigationHandleOpacity(context, ImmersiveNavigationRules.opacityPreferenceFromSlider(value as Int))
            }
            key.startsWith(NAV_GEOMETRY) -> {
                val field = ImmersiveNavigationRules.Geometry.entries.firstOrNull { NAV_GEOMETRY + it.key == key } ?: return SettingsAddonResult(false)
                // The reset icon restores the SystemUI value, stored as "system default" like the app's reset.
                val next = (value as Int).takeIf { it != systemDimenDp(context, field.resource) } ?: ImmersiveNavigationRules.SYSTEM_DEFAULT
                ok(refresh = true) { ModernXposedPreferenceSync.setIntAndSync(context, field.key, field.normalize(next)) }
            }
            key == AOD_DARK -> ok(refresh = true) { LspConfig.setAodInitDarkBrightness(context, value as Int) }
            key == AOD_BRIGHT -> ok(refresh = true) { LspConfig.setAodInitBrightBrightness(context, value as Int) }
            key == AOD_MULTIPLIER -> ok(refresh = true) {
                LspConfig.setAodRunningBrightnessMultiplier(context, FeatureSliderRules.multiplierFromSlider((value as Int) / 10f))
            }
            key.startsWith(SB_MARGIN) -> {
                val state = StatusBarLayoutSettings.state(context)
                val v = value as Int
                val next = when (key.removePrefix(SB_MARGIN)) {
                    "left" -> state.copy(left = v); "right" -> state.copy(right = v)
                    "top" -> state.copy(top = v); "bottom" -> state.copy(bottom = v)
                    else -> return SettingsAddonResult(false)
                }
                ok { StatusBarLayoutSettings.save(context, next) }
            }
            key == ACCOUNT_PERCENT -> ok { SettingsAppearanceSettings.setPercent(context, value as Int) }
            key.startsWith(POWER) -> setPower(context, key.removePrefix(POWER), value)
            key == DENSITY -> ok(refresh = true) {
                if (value as Boolean) com.mi.onextbox.boot.DisplayDensity.enable(context) else com.mi.onextbox.boot.DisplayDensity.restore(context)
            }
            key == DENSITY_DPI -> ok(refresh = true) {
                val dpi = value as Int
                if (dpi < 0) com.mi.onextbox.boot.DisplayDensity.restore(context) else com.mi.onextbox.boot.DisplayDensity.set(context, dpi)
            }
            key == DENSITY_KEEP -> ok { com.mi.onextbox.boot.DisplayDensity.keep(context, value as Boolean) }
            key == APP_ERRORS_ENABLED -> ok(refresh = true) {
                com.mi.onextbox.errors.AppErrorTrackingSettings.setEnabled(context, value as Boolean)
            }
            key == APP_ERRORS_KIND -> (value as? String)?.toIntOrNull()
                ?.let { errorFilter = it; SettingsAddonResult(true, refresh = true) } ?: SettingsAddonResult(false)
            key == PUSH_FILTER -> com.mi.onextbox.push.PushFilter.entries.firstOrNull { it.name == value }
                ?.let { pushFilter = it; SettingsAddonResult(true, refresh = true) } ?: SettingsAddonResult(false)
            key.startsWith(NB_TYPE) -> NotificationPermissionKind.entries.firstOrNull { NB_TYPE + it.name == key }?.let { kind ->
                batchTypes = if (value as Boolean) batchTypes + kind else batchTypes - kind
                SettingsAddonResult(true, refresh = true)
            } ?: SettingsAddonResult(false)
            key.startsWith(NB_APP) -> {
                val pkg = key.removePrefix(NB_APP)
                batchSelected = if (value as Boolean) batchSelected + pkg else batchSelected - pkg
                SettingsAddonResult(true, refresh = true)
            }
            key.startsWith(SB_ORDER) || key.startsWith(SB_SIM_ORDER) -> setIconOrder(context, key, value)
            key == TOUCH_OVERRIDE || key == TOUCH_AUTO_START -> setTouch(context, key, value as Boolean)
            key == COUI_DIVIDERS -> ok { CouiDividerSettings.setEnabled(context, value as Boolean) }
            key == GLASS_ON -> ok(refresh = true) {
                SoftLightGlassSettings.setEnabled(context, value as Boolean)
                if (value) SoftLightGlassSettings.requestInstalledScopes(context)
            }
            key.startsWith(GLASS_SCENE) -> SoftLightGlassSettings.Scene.entries.firstOrNull { GLASS_SCENE + it.name == key }?.let { scene ->
                ok(refresh = true) {
                    val selected = SoftLightGlassSettings.read(context).getValue(SoftLightGlassSettings.SELECTION)
                    SoftLightGlassSettings.save(context, SoftLightGlassSettings.SELECTION,
                        if (value as Boolean) selected or scene.bit else selected and scene.bit.inv())
                }
            } ?: SettingsAddonResult(false)
            key == LG_SURFACE -> LiquidGlassTuning.surfaces.firstOrNull { it.name == value }
                ?.let { liquidSurface = it; SettingsAddonResult(true, refresh = true) } ?: SettingsAddonResult(false)
            key.startsWith(GLASS) -> setGlass(context, key, value)
            key.startsWith(APPS_ENABLED) -> when (key.removePrefix(APPS_ENABLED)) {
                HIDDEN_APPS -> ok(refresh = true) { HideRecentAppsSettings.setEnabled(context, value as Boolean) }
                FLUID_APPS -> ok(refresh = true) { FluidCloudMediaSettings.setEnabled(context, value as Boolean) }
                else -> SettingsAddonResult(false)
            }
            key.startsWith(APPS) -> setApp(context, key, value as Boolean)
            key.startsWith(NOTI_REMOVE) -> LspConfig.NotificationRemovalFeature.entries.firstOrNull { NOTI_REMOVE + it.name == key }
                ?.let { feature -> ok { LspConfig.setNotificationRemovalEnabled(context, feature, value as Boolean) } } ?: SettingsAddonResult(false)
            key == CARRIER_ENABLED -> ok(refresh = true) { CarrierNameSettings.setEnabled(context, value as Boolean) }
            key.startsWith(CARRIER_NAME) -> ok(refresh = true) {
                CarrierNameSettings.setName(context, key.removePrefix(CARRIER_NAME).toInt(), value as String)
            }
            key == ASSISTANT -> AssistantScreenOption.entries.firstOrNull { it.name == value }?.let { option ->
                val result = runBlocking { applyAssistantScreenOption(option) }
                SettingsAddonResult(result.success, if (result.success) null else result.detail, refresh = true)
            } ?: SettingsAddonResult(false)
            (key.startsWith(QS_PCT) || key.startsWith(SIDE_PCT)) && key.endsWith(".color") -> setPercentageColor(context, key, value as String)
            key.startsWith(APPEARANCE) -> {
                val option = SystemUiAppearance.entries.firstOrNull { APPEARANCE + it.name == key } ?: return SettingsAddonResult(false)
                val v = when (value) { is Boolean -> if (value) 1 else 0; is Int -> value; else -> return SettingsAddonResult(false) }
                ok(refresh = option.flag) { option.save(context, v) }
            }
            key.startsWith(SB_LAYOUT) -> {
                val state = StatusBarLayoutSettings.state(context)
                val on = value as Boolean
                val next = when (key.removePrefix(SB_LAYOUT)) {
                    "order" -> state.copy(orderEnabled = on); "margins" -> state.copy(marginsEnabled = on)
                    "vertical" -> state.copy(verticalMarginsEnabled = on)
                    else -> return SettingsAddonResult(false)
                }
                ok(refresh = true) { StatusBarLayoutSettings.save(context, next) }
            }
            key == MONET -> (value as? String)?.toIntOrNull()?.let { mode ->
                ok { LspConfig.setSystemUiMonetColorSpecMode(context, mode) }
            } ?: SettingsAddonResult(false)
            key.startsWith(LFEAT) -> {
                val item = LauncherFeatureItems.all.firstOrNull { LFEAT + it.feature.name == key } ?: return SettingsAddonResult(false)
                ok(refresh = true) { LspConfig.setLauncherFeatureEnabled(context, item.feature, value as Boolean) }
            }
            key == SPACING_OFFSET -> ok { LauncherGestureSettings.saveIconLabelSpacingOffset(context, value as Int) }
            key.startsWith(GESTURE) -> {
                val name = key.removePrefix(GESTURE)
                if (name !in setOf(LauncherGestureSettings.MENU, LauncherGestureSettings.WIDGETS, LauncherGestureSettings.TOP,
                        LauncherGestureSettings.SPACING_ENABLED)) return SettingsAddonResult(false)
                ok(refresh = true) { LauncherGestureSettings.save(context, name, value as Boolean) }
            }
            key == GRID_ENABLED -> ok(refresh = true) {
                LauncherGridSettings.save(context, LauncherGridSettings.state(context).copy(enabled = value as Boolean))
            }
            key == SEARCH_MODE -> (value as? String)?.toIntOrNull()?.let { mode ->
                ok(refresh = true) { LspConfig.setLauncherSearchBarMode(context, mode) }
            } ?: SettingsAddonResult(false)
            key == SEARCH_COMPAT -> ok { LspConfig.setLauncherSearchCompatibilityEnabled(context, value as Boolean) }
            key == WIDGET_LABELS -> ok { LspConfig.setLauncherHideWidgetLabelsEnabled(context, value as Boolean) }
            key == INDICATOR_TAP -> (value as? String)?.toIntOrNull()?.let { target ->
                ok { LauncherIndicatorTap.save(context, target) }
            } ?: SettingsAddonResult(false)
            key.startsWith(KP) -> {
                val name = key.removePrefix(KP)
                when (value) {
                    is Boolean -> KeyboardPictorialSettings.options.firstOrNull { it.key == name }
                        ?.let { ok(refresh = true) { KeyboardPictorialSettings.set(context, name, value) } } ?: SettingsAddonResult(false)
                    is Int -> KeyboardPictorialSettings.options.firstOrNull { "${it.key}_value" == name }?.let { option ->
                        ok { ModernXposedPreferenceSync.setIntAndSync(context, name, value.coerceIn(option.min, option.max)) }
                    } ?: SettingsAddonResult(false)
                    else -> SettingsAddonResult(false)
                }
            }
            key.startsWith(IOS) -> {
                val name = key.removePrefix(IOS)
                when (value) {
                    is Boolean -> ok(refresh = true) { Motion.set(context, name, value) }
                    is Int -> Motion.numbers.firstOrNull { it.key == name }?.let { number -> ok { Motion.set(context, number, value) } }
                        ?: SettingsAddonResult(false)
                    else -> SettingsAddonResult(false)
                }
            }
            key.startsWith(CUSTOM_NUMBER) -> {
                val number = Custom.numbers.firstOrNull { CUSTOM_NUMBER + it.key == key } ?: return SettingsAddonResult(false)
                ok { Custom.set(context, number, value as Int) }
            }
            key == WALLPAPER_MOTION -> ok { WallpaperMotionSettings.save(context, WallpaperMotionSettings.enabled(context), value as Int) }
            key == AOSP_VOLUME -> ok { AospVolumeSettings.setScale(context, value as Int) }
            key.startsWith(BACK) -> {
                val pref = key.removePrefix(BACK)
                when (value) {
                    is Boolean -> ok(refresh = true) { BackGestureSettings.set(context, pref, value) }
                    is Int -> ok { BackGestureSettings.set(context, pref, value) }
                    is String -> value.toIntOrNull()?.let { index -> ok(refresh = true) { BackGestureSettings.set(context, pref, index) } }
                        ?: SettingsAddonResult(false)
                    else -> SettingsAddonResult(false)
                }
            }
            key.startsWith(SPEED) -> {
                val state = NetworkSpeedSettings.state(context)
                val v = value as Int
                val next = when (key.removePrefix(SPEED)) {
                    "interval" -> state.copy(intervalMs = v)
                    "threshold" -> state.copy(lowSpeedThresholdKbps = v)
                    "font" -> state.copy(fontSizeDp = v)
                    else -> return SettingsAddonResult(false)
                }
                ok { NetworkSpeedSettings.save(context, next) }
            }
            key.startsWith(SEARCH_WIDTH) -> ok { LauncherSearchWidth.save(context, key.removePrefix(SEARCH_WIDTH), value as Int) }
            key == DOCK_MODE -> (value as? String)?.toIntOrNull()?.let { mode ->
                ok(refresh = true) { ModernXposedPreferenceSync.setIntAndSync(context, LauncherDockCorners.MODE, mode) }
            } ?: SettingsAddonResult(false)
            key == DOCK_RADIUS -> ok { ModernXposedPreferenceSync.setIntAndSync(context, LauncherDockCorners.RADIUS, value as Int) }
            key == TOP_WIDTH -> ok { LauncherGestureSettings.saveWidth(context, value as Int) }
            key == GRID_COLUMNS || key == GRID_ROWS -> ok {
                val state = LauncherGridSettings.state(context)
                val grid = if (key == GRID_COLUMNS) state.grid.copy(columns = value as Int) else state.grid.copy(rows = value as Int)
                LauncherGridSettings.save(context, state.copy(grid = grid))
            }
            key == NP_ENABLED -> setNotiPanelEnabled(context, value as Boolean)
            key == NP_MODE -> ok(refresh = true) { Prefs.get(context).edit().putBoolean(Prefs.KEY_BUTTON_MODE, value == "button").apply() }
            key == NP_SHOW -> ok { Prefs.get(context).edit().putBoolean(Prefs.KEY_SHOW_NOTI_ONLY, value == "noti_only").apply() }
            key == NP + Prefs.KEY_SYS_BLUR || key == NP + Prefs.KEY_PANEL_SHOT -> ok(refresh = true) {
                // Live blur and captured blur are exclusive, as on the app page.
                val on = value as Boolean
                val edit = Prefs.get(context).edit().putBoolean(key.removePrefix(NP), on)
                if (on) edit.putBoolean(if (key == NP + Prefs.KEY_SYS_BLUR) Prefs.KEY_PANEL_SHOT else Prefs.KEY_SYS_BLUR, false)
                edit.apply()
            }
            key.startsWith(NP) && key.removePrefix(NP) in npBooleans ->
                ok { Prefs.get(context).edit().putBoolean(key.removePrefix(NP), value as Boolean).apply() }
            key.startsWith(NP) && key.removePrefix(NP) in npSliders -> {
                val spec = npSliders.getValue(key.removePrefix(NP))
                ok { Prefs.get(context).edit().putInt(spec.key, (value as Int).coerceIn(spec.min, spec.max)).apply() }
            }
            else -> SettingsAddonResult(false)
        }
    }

    private fun setNotiPanelEnabled(context: Context, on: Boolean): SettingsAddonResult {
        if (on && !Settings.canDrawOverlays(context)) {
            return SettingsAddonResult(false, context.getString(R.string.np_toast_need_overlay), refresh = true)
        }
        Prefs.get(context).edit().putBoolean(Prefs.KEY_ENABLED, on).commit()
        return runCatching {
            if (on) OverlayService.start(context) else OverlayService.stop(context)
            SettingsAddonResult(true)
        }.getOrElse {
            // Android may refuse a foreground-service start requested from the background.
            AppLogStore.w(TAG, "NotiPanel service start from Settings refused" + ": " + it)
            SettingsAddonResult(true, context.getString(R.string.settings_addon_noti_panel_open_app))
        }
    }

    fun action(context: Context, key: String): SettingsAddonResult {
        AppLogStore.i(TAG, "action $key")
        if (key.startsWith(ACTION_SCOPE_REBOOT)) {
            // The app's "기기 전체 재부팅" box: reboot instead of restarting the scope apps.
            val mode = FeaturePageMode.entries.firstOrNull { it.name == key.removePrefix(ACTION_SCOPE_REBOOT) } ?: return SettingsAddonResult(false)
            return restart(context, scopePackages(context, mode).orEmpty(), reboot = true)
        }
        if (key.startsWith("touch.")) touchAction(context, key)?.let { return it }
        if (key == ACTION_OTA_ART_RESTORE) return runCatching { OtaArtwork.save(context, null, null, OtaCrop()) }.fold(
            { SettingsAddonResult(true, refresh = true) },
            { AppLogStore.w(TAG, "OTA artwork restore failed" + ": " + it); SettingsAddonResult(false, context.getString(R.string.ota_art_error), refresh = true) })
        if (key.startsWith(ACTION_APP_ERROR_COPY)) {
            // The app's copy: the full report text on the clipboard.
            val record = key.removePrefix(ACTION_APP_ERROR_COPY).toLongOrNull()
                ?.let { runCatching { com.mi.onextbox.errors.AppErrorRepository.detail(context, it) }.getOrNull() }
                ?: return SettingsAddonResult(false, context.getString(R.string.app_errors_missing))
            return runCatching {
                requireNotNull(context.getSystemService(android.content.ClipboardManager::class.java)).setPrimaryClip(
                    android.content.ClipData.newPlainText(context.getString(R.string.app_errors_title), record.report()))
            }.fold({ SettingsAddonResult(true, context.getString(R.string.app_errors_copied)) },
                { SettingsAddonResult(false, context.getString(R.string.app_errors_action_failed)) })
        }
        if (key.startsWith(ACTION_SCOPE)) {
            val mode = FeaturePageMode.entries.firstOrNull { it.name == key.removePrefix(ACTION_SCOPE) } ?: return SettingsAddonResult(false)
            val packages = scopePackages(context, mode) ?: return SettingsAddonResult(false,
                context.getString(R.string.feature_restart_scope_unsupported))
            return restart(context, packages, reboot = mode == FeaturePageMode.CorePatch || FeatureRestartPlan(packages).requiresDeviceReboot)
        }
        return when (key) {
            ACTION_CARRIER_RESET -> ok(refresh = true) { CarrierNameSettings.resetNames(context) }
            ACTION_NB_REFRESH -> {
                com.mi.onextbox.ui.screens.ManageableAppCatalog.invalidate()
                loadBatch(context)
                SettingsAddonResult(!batchReadFailed, refresh = true)
            }
            ACTION_NB_SELECT -> {
                val eligible = batchStates.filter { it.issue == null && batchTypes.any(it.values::containsKey) }.map { it.target.packageName }.toSet()
                batchSelected = if (eligible.isNotEmpty() && eligible.all { it in batchSelected }) batchSelected - eligible else batchSelected + eligible
                SettingsAddonResult(true, refresh = true)
            }
            ACTION_NB_ENABLE, ACTION_NB_DISABLE ->
                runBatch(context, NotificationBatchEngine.plan(batchStates, batchSelected, batchTypes, key == ACTION_NB_ENABLE), false)
            ACTION_NB_UNDO -> runBatch(context, NotificationBatchEngine.undo(NotificationBatchOperations.state.value.undo), true)
            ACTION_SB_ORDER_RESET -> ok(refresh = true) { StatusBarLayoutSettings.resetOrder(context) }
            ACTION_ESIM_REFRESH -> refreshEsim(context)
            ACTION_APP_ERRORS_CLEAR -> ok(refresh = true) { com.mi.onextbox.errors.AppErrorRepository.clear(context) }
            ACTION_PUSH_REFRESH -> {
                requestPush(context)
                Thread.sleep(1500) // MCS answers within a second or two; then the page re-reads.
                SettingsAddonResult(true, refresh = true)
            }
            ACTION_NP_TEST -> {
                val service = OverlayService.instance
                if (service == null) SettingsAddonResult(false, context.getString(R.string.np_toast_enable_first))
                else {
                    android.os.Handler(android.os.Looper.getMainLooper()).post { service.testShow() }
                    SettingsAddonResult(true)
                }
            }
            ACTION_NP_FIX -> {
                val latch = CountDownLatch(1)
                var fixed = false
                PermissionFixer.restore(context) { fixed = it; latch.countDown() }
                val done = latch.await(20, TimeUnit.SECONDS)
                SettingsAddonResult(done && fixed,
                    context.getString(if (done && fixed) R.string.np_toast_fix_ok else R.string.np_toast_fix_fail), refresh = true)
            }
            else -> SettingsAddonResult(false)
        }
    }

    /** Same scope as the refresh button on the app's feature page; CorePatch always reboots the device. */
    private fun scopePackages(context: Context, mode: FeaturePageMode): List<String>? {
        if (mode == FeaturePageMode.CorePatch) return emptyList()
        val version = SystemAdaptationVersion.ColorOs17
        return runCatching { featureRestartPackages(mode) }.getOrDefault(emptyList()).takeIf { it.isNotEmpty() }
    }

    /** Confirmation text for the page's scope button, or null when the page has nothing to restart. */
    private fun scope(context: Context, mode: FeaturePageMode): String? {
        val packages = scopePackages(context, mode) ?: return null
        val plan = FeatureRestartPlan(packages)
        if (mode == FeaturePageMode.CorePatch || plan.requiresDeviceReboot) return context.getString(R.string.feature_restart_framework_only_summary)
        val pm = context.packageManager
        val labels = plan.appPackages.map { pkg ->
            val label = when (pkg) {
                "com.android.settings" -> context.getString(R.string.tab_settings)
                SYSTEMUI -> context.getString(R.string.section_lsp)
                LAUNCHER -> context.getString(R.string.section_system_desktop)
                else -> runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().lineSequence().first().trim() }.getOrNull()
            }
            if (label.isNullOrBlank() || label == pkg) pkg else "$label ($pkg)"
        }
        return (listOf(context.getString(R.string.feature_restart_scope_confirm_summary), labels.joinToString("\n")) +
            if (plan.includesFramework) listOf(context.getString(R.string.feature_restart_framework_notice)) else emptyList())
            .joinToString("\n\n")
    }

    private fun restart(context: Context, packages: List<String>, reboot: Boolean = false): SettingsAddonResult {
        val result = runBlocking { restartScopePackages(packages, rebootSystem = reboot) }
        return SettingsAddonResult(result.success, context.getString(
            if (result.success) R.string.feature_restart_scope_done else R.string.feature_restart_scope_failed))
    }

    private inline fun ok(refresh: Boolean = false, write: () -> Unit): SettingsAddonResult = runCatching(write)
        .fold({ SettingsAddonResult(true, refresh = refresh) }, {
            AppLogStore.w(TAG, "write failed" + ": " + it)
            SettingsAddonResult(false, refresh = true)
        })
}
