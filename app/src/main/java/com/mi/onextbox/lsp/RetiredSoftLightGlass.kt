package com.mi.onextbox.lsp

import com.mi.onextbox.lsp.compat.HotReloadLifecycle
import com.mi.onextbox.lsp.compat.ModernHotReloadSession

/**
 * The first glass engine is gone. An APK that still ran it hands over hooks and captured views that
 * nothing owns any more, and a hot reload refuses unowned ones, which would turn every feature off.
 */
internal object RetiredSoftLightGlass {
    fun owns(key: String) = "soft-light" in key || "systemui:qs-glass-compiled-program" in key

    fun retirePreviousHooks() {
        val session = ModernHotReloadSession.current ?: return
        HotReloadLifecycle.discardRestoredStates(::owns)
        // Where the old glass was the only hook, the new generation has none.
        if (session.retireStableHooks(::owns)) session.acceptEmptyHookSet()
    }
}
