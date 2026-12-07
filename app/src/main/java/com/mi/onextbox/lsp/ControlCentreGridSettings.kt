package com.mi.onextbox.lsp

import android.content.Context
import com.mi.onextbox.lsp.compat.HookConfigSnapshot
import com.mi.onextbox.lsp.controlcentre.PanelSettings

/** Control Centre grid (move and resize tiles from the pencil menu); SystemUI, applies after it restarts. */
internal object ControlCentreGridSettings {
    const val KEY = PanelSettings.ENABLED
    /** Stock tile names under compact tiles; read live by the grid in SystemUI. */
    const val TILE_NAMES_KEY = PanelSettings.TILE_NAMES
    /** Folders open with wide two-column tiles; read live by the grid in SystemUI. */
    const val WIDE_FOLDERS_KEY = PanelSettings.WIDE_FOLDERS
    /** Vertical page rail at the right edge of the Control Centre; read live by the grid in SystemUI. */
    const val PAGE_RAIL_KEY = PanelSettings.PAGE_RAIL

    fun enabled(context: Context) = LspPreferenceStore.prefs(context).getBoolean(KEY, false)
    fun set(context: Context, enabled: Boolean) = put(context, KEY, enabled)
    fun enabledXposed() = HookConfigSnapshot.boolean(KEY, false) == true

    fun tileNames(context: Context) = LspPreferenceStore.prefs(context).getBoolean(TILE_NAMES_KEY, true)
    fun setTileNames(context: Context, enabled: Boolean) = put(context, TILE_NAMES_KEY, enabled)

    fun wideFolders(context: Context) = LspPreferenceStore.prefs(context).getBoolean(WIDE_FOLDERS_KEY, false)
    fun setWideFolders(context: Context, enabled: Boolean) = put(context, WIDE_FOLDERS_KEY, enabled)

    fun pageRail(context: Context) = LspPreferenceStore.prefs(context).getBoolean(PAGE_RAIL_KEY, false)
    fun setPageRail(context: Context, enabled: Boolean) = put(context, PAGE_RAIL_KEY, enabled)

    private fun put(context: Context, key: String, value: Boolean) {
        check(LspPreferenceStore.prefs(context).edit().putBoolean(key, value).commit())
        LspConfig.syncReadableState(context)
    }
}
