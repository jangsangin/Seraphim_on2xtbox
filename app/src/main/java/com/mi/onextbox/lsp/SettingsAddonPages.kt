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
import com.mi.onextbox.ui.common.FeatureCatalogPreference
import com.mi.onextbox.ui.common.restartScopePackages
import com.mi.onextbox.ui.screens.EnabledFeatureActions
import com.mi.onextbox.ui.screens.EnabledFeatureCatalog
import com.mi.onextbox.ui.screens.FeaturePageMode
import com.mi.onextbox.ui.screens.LauncherFeatureItems
import com.mi.onextbox.ui.screens.featurePageTitle
import com.mi.onextbox.ui.screens.folderTileSizeLabel
import com.mi.onextbox.ui.screens.oxygen15DesktopIconTitles
import com.mi.onextbox.ui.screens.railIconLabel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking

/** One row of an add-on page; SettingsAddonHost maps each type to a stock COUI preference. */
internal sealed interface SettingsAddonRow {
    data class Category(val title: String) : SettingsAddonRow
    data class Switch(val key: String, val title: String, val summary: String, val checked: Boolean, val enabled: Boolean = true) : SettingsAddonRow
    data class Choice(val key: String, val title: String, val summary: String, val labels: List<String>, val values: List<String>, val selected: String) : SettingsAddonRow
    data class Slider(val key: String, val title: String, val summary: String, val min: Int, val max: Int, val value: Int) : SettingsAddonRow
    data class Page(val target: String, val title: String, val summary: String) : SettingsAddonRow
    data class Link(val title: String, val summary: String, val intent: Intent) : SettingsAddonRow
    data class Action(val key: String, val title: String, val summary: String, val confirm: String? = null) : SettingsAddonRow
    data class Info(val title: String, val summary: String) : SettingsAddonRow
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
    private const val NOTIFICATION_MANAGER = "com.oplus.notificationmanager"

    // Keys: <namespace>.<name>
    private const val CC = "cc."
    private const val CORE = "corepatch."
    private const val BADGE = "badge."
    private const val NP = "np."
    private const val ENABLED = "enabled."
    private const val CC_ENABLED = "cc.enabled"
    private const val CC_TILE_NAMES = "cc.tile_names"
    private const val CC_FOLDER_SIZE = "cc.folder_size"
    private const val CC_LOCK_ACTIONS = "cc.lock_actions"
    private const val CC_RAIL = "cc.rail"
    private const val CC_RAIL_ICON = "cc.rail_icon."
    private const val NP_ENABLED = "np.enabled"
    private const val NP_MODE = "np.mode"
    private const val NP_SHOW = "np.show"
    private const val ACTION_RESTART_SYSTEMUI = "restart.systemui"
    private const val ACTION_RESTART_LAUNCHER = "restart.launcher"
    private const val ACTION_REBOOT = "reboot"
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

    fun title(context: Context, page: String): String = enabledGroup(page)?.let { featurePageTitle(context, it) } ?: context.getString(when (page) {
        C.PAGE_CONTROL_CENTRE -> R.string.feature_group_control_center
        C.PAGE_CORE_PATCH -> R.string.corepatch_title
        C.PAGE_BADGES -> R.string.launcher_group_badges
        C.PAGE_NOTI_PANEL -> R.string.np_app_name
        else -> R.string.app_name
    })

    fun rows(context: Context, page: String): List<SettingsAddonRow>? = when (page) {
        C.PAGE_MAIN -> main(context)
        C.PAGE_CONTROL_CENTRE -> controlCentre(context) + pilotExtras(context, page)
        C.PAGE_CORE_PATCH -> corePatch(context) + pilotExtras(context, page)
        C.PAGE_BADGES -> badges(context) + pilotExtras(context, page)
        C.PAGE_NOTI_PANEL -> notiPanel(context) + pilotExtras(context, page)
        else -> enabledGroup(page)?.let { enabledFeatures(context, it) }
    }

    fun pageBundle(context: Context, page: String): Bundle? {
        val rows = rows(context, page) ?: return null
        return Bundle().apply {
            putString(C.TITLE, title(context, page))
            putParcelableArrayList(C.ROWS, ArrayList(rows.map { toBundle(it) }))
        }
    }

    fun toBundle(row: SettingsAddonRow): Bundle = Bundle().apply {
        when (row) {
            is SettingsAddonRow.Category -> { putString(C.TYPE, C.TYPE_CATEGORY); putString(C.TITLE, row.title) }
            is SettingsAddonRow.Switch -> {
                putString(C.TYPE, C.TYPE_SWITCH); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); putBoolean(C.VALUE, row.checked); putBoolean(C.ENABLED, row.enabled)
            }
            is SettingsAddonRow.Choice -> {
                putString(C.TYPE, C.TYPE_CHOICE); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); putStringArray(C.LABELS, row.labels.toTypedArray())
                putStringArray(C.VALUES, row.values.toTypedArray()); putString(C.VALUE, row.selected)
            }
            is SettingsAddonRow.Slider -> {
                putString(C.TYPE, C.TYPE_SLIDER); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); putInt(C.MIN, row.min); putInt(C.MAX, row.max); putInt(C.VALUE, row.value)
            }
            is SettingsAddonRow.Page -> {
                putString(C.TYPE, C.TYPE_PAGE); putString(C.TARGET, row.target); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary)
            }
            is SettingsAddonRow.Link -> {
                putString(C.TYPE, C.TYPE_LINK); putString(C.TITLE, row.title); putString(C.SUMMARY, row.summary)
                putParcelable(C.INTENT, row.intent)
            }
            is SettingsAddonRow.Action -> {
                putString(C.TYPE, C.TYPE_ACTION); putString(C.KEY, row.key); putString(C.TITLE, row.title)
                putString(C.SUMMARY, row.summary); row.confirm?.let { putString(C.CONFIRM, it) }
            }
            is SettingsAddonRow.Info -> { putString(C.TYPE, C.TYPE_INFO); putString(C.TITLE, row.title); putString(C.SUMMARY, row.summary) }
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

    /** Catalog entries the dedicated pages already show as their own rows. */
    private fun covered(): Set<Int> = setOf(R.string.control_centre_grid_title) +
        CorePatchSettings.Option.entries.map { it.title } + LauncherFeatureItems.badges.map { it.title }

    /** Features 리노 has turned on, by app feature page (the same split as the app's pages). */
    private fun activePages(context: Context): Map<FeaturePageMode, List<EnabledFeatureCatalog.Entry>> =
        runBlocking { EnabledFeatureCatalog.read(context) }.groupBy { it.page }.toSortedMap(compareBy { it.ordinal })

    /** Only what 리노 has turned on, one page per app feature page (그대로 앱의 페이지 구분). */
    private fun main(context: Context): List<SettingsAddonRow> {
        val pages = activePages(context).map { (mode, entries) ->
            SettingsAddonRow.Page(C.PAGE_ENABLED_PREFIX + mode.name, featurePageTitle(context, mode),
                context.getString(R.string.enabled_features_group_count, entries.size))
        }.toMutableList<SettingsAddonRow>()
        // NotiPanel runs inside the app and is not in the feature inventory; list it while it is on.
        if (Prefs.enabled(context)) pages += SettingsAddonRow.Page(C.PAGE_NOTI_PANEL, title(context, C.PAGE_NOTI_PANEL),
            context.getString(R.string.np_set_enable))
        if (pages.isEmpty()) pages += SettingsAddonRow.Info(context.getString(R.string.enabled_features_empty), "")
        return listOf(SettingsAddonRow.Category(context.getString(R.string.enabled_features_title))) + pages + mainModule(context)
    }

    /** Other turned-on features of the same app page, below the dedicated rows. */
    private fun pilotExtras(context: Context, page: String): List<SettingsAddonRow> {
        val mode = pilotModes.entries.firstOrNull { it.value == page }?.key ?: return emptyList()
        val covered = covered()
        val extras = activePages(context)[mode].orEmpty().filter { it.title !in covered }
        if (extras.isEmpty()) return emptyList()
        val actions = EnabledFeatureActions()
        return listOf(SettingsAddonRow.Category(context.getString(R.string.enabled_features_title))) +
            extras.map { entryRow(context, actions, it) }
    }

    private fun mainModule(context: Context): List<SettingsAddonRow> = listOf(
        SettingsAddonRow.Category(context.getString(R.string.settings_addon_module)),
        SettingsAddonRow.Link(context.getString(R.string.settings_addon_open_app), context.getString(R.string.settings_addon_open_app_summary),
            Intent.makeMainActivity(ComponentName(context.packageName, "${context.packageName}.MainActivity"))),
    )

    /** Features 리노 has turned on (the app's "enabled features" inventory), grouped like the app page. */
    private fun enabledFeatures(context: Context, mode: FeaturePageMode): List<SettingsAddonRow> {
        val entries = activePages(context)[mode].orEmpty()
        if (entries.isEmpty()) return listOf(SettingsAddonRow.Info(context.getString(R.string.enabled_features_empty), ""))
        val actions = EnabledFeatureActions()
        return listOf(SettingsAddonRow.Category(featurePageTitle(context, mode))) +
            entries.map { entryRow(context, actions, it) } +
            SettingsAddonRow.Info("", context.getString(R.string.settings_addon_enabled_notice))
    }

    private fun entryRow(context: Context, actions: EnabledFeatureActions, entry: EnabledFeatureCatalog.Entry): SettingsAddonRow {
        val title = context.getString(entry.title)
        val detail = runCatching { EnabledFeatureCatalog.detail(context, entry.title) }.getOrDefault("")
        directKey(entry.title)?.let { key -> return SettingsAddonRow.Switch(key, title, detail, true) }
        return if (actions.supports(entry.title)) {
            SettingsAddonRow.Switch(ENABLED + context.resources.getResourceEntryName(entry.title), title, detail, true)
        } else {
            // Features with their own editors or risk dialogs stay in the app.
            SettingsAddonRow.Link(title, detail.ifBlank { context.getString(R.string.settings_addon_open_app) },
                Intent.makeMainActivity(ComponentName(context.packageName, "${context.packageName}.MainActivity")))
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
        rows += SettingsAddonRow.Category(context.getString(R.string.settings_addon_apply))
        rows += SettingsAddonRow.Action(ACTION_RESTART_SYSTEMUI, context.getString(R.string.settings_addon_restart_systemui),
            context.getString(R.string.settings_addon_restart_systemui_summary))
        return rows
    }

    private fun corePatch(context: Context): List<SettingsAddonRow> {
        val adaptation = FeatureCatalogPreference.current(context).adaptation ?: SystemAdaptationVersion.ColorOs17
        return listOf(SettingsAddonRow.Category("CorePatch N")) +
            CorePatchSettings.availableOptions(adaptation).map { option ->
                SettingsAddonRow.Switch(CORE + option.key, context.getString(option.title), context.getString(option.summary),
                    CorePatchSettings.enabled(context, option))
            } + listOf(
                SettingsAddonRow.Category(context.getString(R.string.settings_addon_apply)),
                SettingsAddonRow.Action(ACTION_REBOOT, context.getString(R.string.feature_restart_device_action),
                    context.getString(R.string.feature_restart_device_summary),
                    confirm = context.getString(R.string.feature_restart_framework_only_summary)),
            )
    }

    private fun badgeItems(context: Context) = LauncherFeatureItems.badges.filter {
        FeatureCatalogPreference.current(context).adaptation != SystemAdaptationVersion.OxygenOs15 || it.title in oxygen15DesktopIconTitles
    }

    private fun badges(context: Context): List<SettingsAddonRow> =
        listOf(SettingsAddonRow.Category(context.getString(R.string.launcher_group_badges))) +
            badgeItems(context).map { item ->
                SettingsAddonRow.Switch(BADGE + item.feature.name, context.getString(item.title),
                    if (item.summary != 0) context.getString(item.summary) else "",
                    LspConfig.isLauncherFeatureEnabled(context, item.feature))
            } + listOf(
                SettingsAddonRow.Category(context.getString(R.string.settings_addon_apply)),
                SettingsAddonRow.Action(ACTION_RESTART_LAUNCHER, context.getString(R.string.settings_addon_restart_launcher),
                    context.getString(R.string.settings_addon_restart_launcher_summary)),
            )

    private fun notiPanel(context: Context): List<SettingsAddonRow> {
        val overlayOk = Settings.canDrawOverlays(context)
        val listenerOk = NotiListenerService.hasAccess(context)
        val a11yOk = A11yService.isEnabledInSettings(context)
        val buttonMode = Prefs.buttonMode(context)
        val sysBlur = Prefs.sysBlur(context)
        fun s(id: Int) = context.getString(id)
        fun switch(key: String, title: Int, sub: Int?, enabled: Boolean = true) = SettingsAddonRow.Switch(NP + key, s(title), sub?.let(::s).orEmpty(),
            Prefs.get(context).getBoolean(key, npBooleans.getValue(key)), enabled)
        fun slider(spec: NpSlider) = SettingsAddonRow.Slider(NP + spec.key, s(spec.title), spec.sub?.let(::s).orEmpty(), spec.min, spec.max,
            Prefs.get(context).getInt(spec.key, defaultOf(spec.key)).coerceIn(spec.min, spec.max))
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
        return when (key) {
            ACTION_RESTART_SYSTEMUI -> restart(context, listOf(SYSTEMUI))
            ACTION_RESTART_LAUNCHER -> restart(context, listOf(LAUNCHER, NOTIFICATION_MANAGER))
            ACTION_REBOOT -> restart(context, emptyList(), reboot = true)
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
