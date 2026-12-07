package com.mi.onextbox.lsp

import android.content.Context
import com.mi.onextbox.lsp.compat.HookConfigSnapshot

/**
 * "Unlock 165 Hz": the idle 1 Hz drop and the 'Max 165Hz' menu label. Separate from the native
 * extreme-rate menu unlock it builds on; turning it on also turns that unlock on.
 */
internal object Refresh165Settings {
    const val KEY = "refresh_165_idle_downshift_enabled"

    fun enabled(context: Context) = LspPreferenceStore.prefs(context).getBoolean(KEY, false)
    fun enabledXposed() = HookConfigSnapshot.boolean(KEY, false) == true

    /** Active only while the native menu unlock is on as well. */
    fun activeXposed() = enabledXposed() && LspConfig.isSettingsRefreshRateUnlockedXposed()

    fun set(context: Context, enabled: Boolean) {
        if (enabled && !LspConfig.isSettingsRefreshRateUnlocked(context)) {
            LspConfig.setSettingsRefreshRateUnlocked(context, true)
        }
        ModernXposedPreferenceSync.setBooleanAndSync(context, KEY, enabled)
    }
}
