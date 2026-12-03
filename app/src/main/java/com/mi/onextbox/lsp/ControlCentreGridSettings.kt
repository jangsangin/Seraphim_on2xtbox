package com.mi.onextbox.lsp

import android.content.Context
import com.mi.onextbox.lsp.compat.HookConfigSnapshot
import com.mi.onextbox.lsp.controlcentre.PanelSettings

/** Control Centre grid (move and resize tiles from the pencil menu); SystemUI, applies after it restarts. */
internal object ControlCentreGridSettings {
    const val KEY = PanelSettings.ENABLED

    fun enabled(context: Context) = LspPreferenceStore.prefs(context).getBoolean(KEY, false)
    fun set(context: Context, enabled: Boolean) {
        check(LspPreferenceStore.prefs(context).edit().putBoolean(KEY, enabled).commit())
        LspConfig.syncReadableState(context)
    }
    fun enabledXposed() = HookConfigSnapshot.boolean(KEY, false) == true
}
