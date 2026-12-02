package com.mi.onextbox.lsp

import android.content.Context
import com.mi.onextbox.lsp.compat.HookConfigSnapshot

/** Free resizing of Control Center tiles in edit mode (SystemUI; applies after SystemUI restarts). */
internal object QsFreeResizeSettings {
    const val KEY = "systemui_qs_free_resize_enabled"

    fun enabled(context: Context) = LspPreferenceStore.prefs(context).getBoolean(KEY, false)
    fun set(context: Context, enabled: Boolean) {
        check(LspPreferenceStore.prefs(context).edit().putBoolean(KEY, enabled).commit())
        LspConfig.syncReadableState(context)
    }
    fun enabledXposed() = HookConfigSnapshot.boolean(KEY, false) == true
}
