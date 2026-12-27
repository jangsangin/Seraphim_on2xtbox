package com.mi.onextbox.lsp

import android.content.Context
import com.mi.onextbox.lsp.compat.HookConfigSnapshot
import com.mi.onextbox.lsp.controlcentre.PanelSettings

/** Control Centre grid (move and resize tiles from the pencil menu); SystemUI, applies after it restarts. */
internal object ControlCentreGridSettings {
    const val KEY = PanelSettings.ENABLED
    /** Stock tile names under compact tiles; read live by the grid in SystemUI. */
    const val TILE_NAMES_KEY = PanelSettings.TILE_NAMES
    /** Tiles and spacing in the stock size; read live by the grid in SystemUI. */
    const val STOCK_TILE_SIZE_KEY = PanelSettings.STOCK_TILE_SIZE
    /** Folders open with wide two-column tiles; read live by the grid in SystemUI. */
    const val WIDE_FOLDERS_KEY = PanelSettings.WIDE_FOLDERS
    /** Tile size inside an open folder (1x1, 2x1, 2x2 or 4x1); read live by the grid in SystemUI. */
    const val FOLDER_TILE_SIZE_KEY = PanelSettings.FOLDER_TILE_SIZE
    /** Tiles act on the lock screen without the unlock screen; read live by the grid in SystemUI. */
    const val LOCK_SCREEN_ACTIONS_KEY = PanelSettings.LOCK_SCREEN_ACTIONS
    /** Vertical page rail at the right edge of the Control Centre; read live by the grid in SystemUI. */
    const val PAGE_RAIL_KEY = PanelSettings.PAGE_RAIL
    /** Rail mark of each page (heart, music, ...), like favourites; read live by the grid in SystemUI. */
    const val PAGE_RAIL_ICONS_KEY = PanelSettings.PAGE_RAIL_ICONS
    /** Control Centre theme: "system" (follow dark mode), "dark" or "light"; read live by the grid in SystemUI. */
    const val SHADE_THEME_KEY = PanelSettings.SHADE_THEME
    /** Theme values, in the order the settings offer them. */
    val SHADE_THEMES = listOf("system", "dark", "light")

    fun enabled(context: Context) = LspPreferenceStore.prefs(context).getBoolean(KEY, false)
    fun set(context: Context, enabled: Boolean) = put(context, KEY, enabled)
    fun enabledXposed() = HookConfigSnapshot.boolean(KEY, false) == true

    fun tileNames(context: Context) = LspPreferenceStore.prefs(context).getBoolean(TILE_NAMES_KEY, true)
    fun setTileNames(context: Context, enabled: Boolean) = put(context, TILE_NAMES_KEY, enabled)

    fun stockTileSize(context: Context) = LspPreferenceStore.prefs(context).getBoolean(STOCK_TILE_SIZE_KEY, false)
    fun setStockTileSize(context: Context, enabled: Boolean) = put(context, STOCK_TILE_SIZE_KEY, enabled)

    fun wideFolders(context: Context) = LspPreferenceStore.prefs(context).getBoolean(WIDE_FOLDERS_KEY, false)
    fun setWideFolders(context: Context, enabled: Boolean) = put(context, WIDE_FOLDERS_KEY, enabled)

    /** The chosen folder tile size; without one, the old "wide folders" switch decides (2x1 or 1x1). */
    fun folderTileSize(context: Context): String {
        val prefs = LspPreferenceStore.prefs(context)
        val stored = prefs.getString(FOLDER_TILE_SIZE_KEY, "") ?: ""
        if (stored in PanelSettings.FOLDER_TILE_SIZES) return stored
        return if (prefs.getBoolean(WIDE_FOLDERS_KEY, false)) "2x1" else "1x1"
    }

    fun setFolderTileSize(context: Context, size: String) {
        require(size in PanelSettings.FOLDER_TILE_SIZES)
        check(LspPreferenceStore.prefs(context).edit().putString(FOLDER_TILE_SIZE_KEY, size).commit())
        LspConfig.syncReadableState(context)
    }

    fun lockScreenActions(context: Context) =
        LspPreferenceStore.prefs(context).getBoolean(LOCK_SCREEN_ACTIONS_KEY, false)
    fun setLockScreenActions(context: Context, enabled: Boolean) = put(context, LOCK_SCREEN_ACTIONS_KEY, enabled)

    fun pageRail(context: Context) = LspPreferenceStore.prefs(context).getBoolean(PAGE_RAIL_KEY, false)
    fun setPageRail(context: Context, enabled: Boolean) = put(context, PAGE_RAIL_KEY, enabled)

    fun pageRailIcons(context: Context): List<String> =
        PanelSettings.parseRailIcons(LspPreferenceStore.prefs(context).getString(PAGE_RAIL_ICONS_KEY, "") ?: "")

    fun setPageRailIcons(context: Context, icons: List<String>) {
        check(LspPreferenceStore.prefs(context).edit()
            .putString(PAGE_RAIL_ICONS_KEY, PanelSettings.formatRailIcons(icons)).commit())
        LspConfig.syncReadableState(context)
    }

    fun shadeTheme(context: Context): String =
        PanelSettings.ShadeTheme.fromValue(LspPreferenceStore.prefs(context).getString(SHADE_THEME_KEY, "system"))
            .settingValue()

    fun setShadeTheme(context: Context, theme: String) {
        require(theme in SHADE_THEMES)
        check(LspPreferenceStore.prefs(context).edit().putString(SHADE_THEME_KEY, theme).commit())
        LspConfig.syncReadableState(context)
    }

    private fun put(context: Context, key: String, value: Boolean) {
        check(LspPreferenceStore.prefs(context).edit().putBoolean(key, value).commit())
        LspConfig.syncReadableState(context)
    }
}
