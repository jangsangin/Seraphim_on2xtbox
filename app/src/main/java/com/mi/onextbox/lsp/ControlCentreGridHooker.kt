package com.mi.onextbox.lsp

import com.mi.onextbox.lsp.compat.HotReloadLifecycle
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import com.mi.onextbox.lsp.controlcentre.ControlCentreModule
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Control Centre grid in SystemUI (code ported from Yamada, package lsp.controlcentre): one grid for the
 * top and lower tile areas, tiles moved and resized from the pencil menu. Installed only when the switch
 * is on at SystemUI start; turning it off later returns the panel to the stock layout right away.
 */
internal object ControlCentreGridHooker {
    private const val TAG = "ControlCentreGrid"
    private const val PREFERENCES_GROUP = "lsp_features"
    private val installed = AtomicBoolean(false)

    fun hook(loader: ClassLoader) {
        if (!ControlCentreGridSettings.enabledXposed() || !installed.compareAndSet(false, true)) return
        val settings = ModernHookRuntime.remotePreferences(PREFERENCES_GROUP) ?: run {
            installed.set(false)
            HookLog.w(TAG, "Control Centre grid unavailable: LSPosed preferences are not attached")
            return
        }
        val module = ControlCentreModule(settings)
        HotReloadLifecycle.register(
            "$TAG@${System.identityHashCode(loader)}",
            capture = module::capture,
            detach = module::detach,
            restore = module::restore,
        )
        val error = module.install(loader)
        if (error != null) {
            installed.set(false)
            HookLog.w(TAG, "Control Centre grid unavailable: $error")
        } else {
            HookLog.i(TAG, "Control Centre grid installed")
        }
    }
}
