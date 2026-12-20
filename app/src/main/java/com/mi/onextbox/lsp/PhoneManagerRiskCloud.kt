package com.mi.onextbox.lsp

import android.content.Context
import android.view.Display
import com.mi.onextbox.lsp.compat.HookConfigSnapshot
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import io.github.libxposed.api.XposedInterface
import java.util.concurrent.atomic.AtomicBoolean

internal object PhoneManagerRiskCloudSettings {
    const val KEY = "phonemanager_hide_risk_app_cloud"
    fun enabled(context: Context) = LspPreferenceStore.prefs(context).getBoolean(KEY, false)
    fun enabledXposed() = HookConfigSnapshot.boolean(KEY, false) == true
    fun set(context: Context, enabled: Boolean) {
        check(LspPreferenceStore.prefs(context).edit().putBoolean(KEY, enabled).commit())
        LspConfig.syncReadableState(context)
    }
}

internal object PhoneManagerRiskCloudHooker {
    private const val TAG = "ONextBox-PhoneManagerRiskCloud"
    private const val OWNER = "com.oplus.phonemanager.virusdetect.riskapptips.RiskAppTipsCardHelperKt"
    private const val FALLBACK_LOG = "showRiskTips: no display context, fallback to notification"

    // Depth of showRiskTips coroutine bodies currently running on this thread.
    private val inShowRiskTips = ThreadLocal.withInitial { 0 }

    /**
     * ColorOS 17.0.2: RiskAppTipsCardHelperKt.getVisualContext was inlined by R8 into the showRiskTips
     * coroutine body, so the static helper no longer exists. The inlined code is
     * Context.getDisplay()/DisplayManager.getDisplay(0) -> Context.createDisplayContext(display), and a null
     * result takes the native "fallback to notification" branch. We reproduce the old behaviour by making
     * ContextImpl.createDisplayContext return null, but only while a showRiskTips invokeSuspend is running.
     */
    fun hook(loader: ClassLoader, apkPath: String) {
        val prefix = "$TAG@${System.identityHashCode(loader)}:"
        runCatching {
            val callers = HostDexMetadata.methods(loader, apkPath, "phone-manager-risk-cloud", "v2") { dex ->
                val methods = dex.findMethod {
                    matcher {
                        usingStrings(FALLBACK_LOG)
                        name = "invokeSuspend"
                        paramTypes("java.lang.Object")
                        returnType = "java.lang.Object"
                    }
                }.filter { it.className.startsWith("$OWNER\$showRiskTips\$") }
                    .filter { candidate ->
                        candidate.invokes.any { it.className == "android.content.Context" && it.name == "createDisplayContext" }
                    }
                    .map { it.getMethodInstance(loader) }.also { require(it.isNotEmpty()) }
                mapOf("callers" to methods.toTypedArray())
            }.getValue("callers").toList()
            val createDisplayContext = Class.forName("android.app.ContextImpl")
                .getDeclaredMethod("createDisplayContext", Display::class.java)
            require(createDisplayContext.returnType == Context::class.java)
            // Keep AOT/JIT from inlining createDisplayContext past the hook inside the coroutine body.
            callers.forEach { ModernHookRuntime.requireModule().deoptimize(it) }
            val reached = AtomicBoolean()
            callers.forEachIndexed { index, caller ->
                ModernHookRegistry.installFast("${prefix}caller$index", caller, XposedInterface.Hooker { chain ->
                    if (!PhoneManagerRiskCloudSettings.enabledXposed()) chain.proceed()
                    else {
                        inShowRiskTips.set(inShowRiskTips.get() + 1)
                        try { chain.proceed() } finally { inShowRiskTips.set(inShowRiskTips.get() - 1) }
                    }
                })
            }
            ModernHookRegistry.installFast("${prefix}display", createDisplayContext, XposedInterface.Hooker { chain ->
                if (PhoneManagerRiskCloudSettings.enabledXposed() && inShowRiskTips.get() > 0) {
                    if (reached.compareAndSet(false, true)) HookLog.i(TAG, "Risk-app cloud redirected to native ordinary notification")
                    null
                } else chain.proceed()
            })
            HookLog.i(TAG, "Risk-app cloud fallback hook installed (${callers.size} caller(s))")
        }.onFailure {
            ModernHookRegistry.unhookPrefix(prefix)
            HookLog.w(TAG, "Risk-app cloud adapter unavailable; stock behavior retained", it)
        }
    }
}
