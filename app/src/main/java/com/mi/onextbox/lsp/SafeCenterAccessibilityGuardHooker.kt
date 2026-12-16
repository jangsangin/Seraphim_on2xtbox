package com.mi.onextbox.lsp

import android.content.Intent
import android.os.Bundle
import com.mi.onextbox.BuildConfig
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernReflect
import io.github.libxposed.api.XposedInterface

/**
 * ColorOS SafeCenter keeps popping "'ONextBox'에 대한 접근성 서비스 활성화됨" (keep using / turn accessibility off)
 * for the notification panel's accessibility service. The sheet is SafeCenter's AccessibilityGuideCloseActivity,
 * started with extras mode (1 = one app in "pkgName", else "pkgNameList") and showReason. ONextBox's own package is
 * taken out of those extras before the activity reads them; with no app left the stock activity finishes on its own
 * ("illegal argument ... null or empty"), and other apps on the same sheet are still shown.
 */
internal object SafeCenterAccessibilityGuardHooker {
    private const val TAG = "ONextBox-A11yGuard"
    private const val ACTIVITY = "com.oplus.safecenter.accessibility.AccessibilityGuideCloseActivity"

    fun hook(loader: ClassLoader) {
        runCatching {
            val activity = ModernReflect.findClass(ACTIVITY, loader)
            val prefix = "$TAG@${System.identityHashCode(loader)}:"
            val onCreate = activity.getDeclaredMethod("onCreate", Bundle::class.java)
            ModernHookRegistry.installFast(prefix + "onCreate", onCreate, XposedInterface.Hooker { chain ->
                (ModernReflect.callMethod(chain.thisObject, "getIntent") as? Intent)?.let { strip(it, "onCreate") }
                chain.proceed()
            })
            val onNewIntent = activity.getDeclaredMethod("onNewIntent", Intent::class.java)
            ModernHookRegistry.installFast(prefix + "onNewIntent", onNewIntent, XposedInterface.Hooker { chain ->
                (chain.getArg(0) as? Intent)?.let { strip(it, "onNewIntent") }
                chain.proceed()
            })
            HookLog.i(TAG, "SafeCenter accessibility warning skips ${BuildConfig.APPLICATION_ID}")
        }.onFailure { HookLog.w(TAG, "SafeCenter accessibility warning hook unavailable", it) }
    }

    private fun strip(intent: Intent, where: String) {
        runCatching {
            val own = BuildConfig.APPLICATION_ID
            if (intent.getIntExtra("mode", -1) == 1) {
                if (intent.getStringExtra("pkgName") == own) {
                    intent.putExtra("pkgName", "")
                    HookLog.i(TAG, "$where: accessibility warning for ONextBox skipped (showReason=${intent.getIntExtra("showReason", -1)})")
                }
            } else {
                val list = intent.getStringArrayListExtra("pkgNameList") ?: return
                if (own !in list) return
                intent.putStringArrayListExtra("pkgNameList", ArrayList(list.filter { it != own }))
                HookLog.i(TAG, "$where: ONextBox removed from the accessibility warning (${list.size - 1} other app(s) left)")
            }
        }.onFailure { HookLog.w(TAG, "Could not filter the accessibility warning", it) }
    }
}
