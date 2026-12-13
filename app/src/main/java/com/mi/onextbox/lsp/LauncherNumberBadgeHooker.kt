package com.mi.onextbox.lsp

import com.mi.onextbox.lsp.LspConfig.LauncherFeature
import com.mi.onextbox.lsp.compat.HookConfigSnapshot
import com.mi.onextbox.lsp.compat.ModernHookRegistry

/**
 * Number badges for every app (ColorOS 17), matching BadgeAll v1.3.
 *
 * Stock only shows number badges for apps that report a count themselves and are on the supported list.
 * - com.oplus.notificationmanager: framework OplusNotificationManager.isNumbadgeSupport → true (newer
 *   builds, obfuscated backend), plus legacy NotificationBackend.isNumBadgeSupportForPackage → true, so the
 *   badge settings no longer treat apps as "unsupported" in number mode.
 * - com.android.launcher (OplusDotInfo, not obfuscated): in number mode, fall back to the notification
 *   count when the app reported no number. Legacy FeatureOption.isAllSupportNumBadge → true when present.
 * Turning the switch off leaves the stock behaviour untouched.
 */
internal object LauncherNumberBadgeHooker {
    private const val TAG = "LauncherNumberBadge"
    private const val FRAMEWORK_NOTIFICATION_MANAGER = "android.app.OplusNotificationManager"

    private fun enabled() = HookConfigSnapshot.boolean(LauncherFeature.AllNumberBadge.key, false)
        ?: LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.AllNumberBadge)

    fun hookOxygen15NotificationManager(loader: ClassLoader) {
        SystemUiHookActivation.installReversible("o15:notification-number-badge", setOf(LauncherFeature.AllNumberBadge.key),
            ::enabled, { (it.declaringClass.name == "com.oplus.notificationmanager.NotificationBackend" &&
                it.name == "isNumBadgeSupportForPackage") ||
                (it.declaringClass.name == FRAMEWORK_NOTIFICATION_MANAGER && it.name == "isNumbadgeSupport") }) {
            installNotificationManager(loader, migrate = true)
        }
    }

    fun hookNotificationManager(loader: ClassLoader) = installNotificationManager(loader, migrate = false)

    private fun installNotificationManager(loader: ClassLoader, migrate: Boolean) {
        var total = 0
        fun hookSupport(cls: Class<*>, name: String, keyPrefix: String): Int {
            val methods = cls.declaredMethods.filter { it.name == name }
            methods.forEachIndexed { i, m ->
                val hook = io.github.libxposed.api.XposedInterface.Hooker { chain ->
                    if (enabled()) true else chain.proceed()
                }
                if (migrate) ModernHookRegistry.installFastMigrating("$TAG:$keyPrefix$i", m, 0, hook)
                else ModernHookRegistry.installFast("$TAG:$keyPrefix$i", m, hook)
            }
            return methods.size
        }
        // Newer notification manager builds: the backend is obfuscated (e.g. w8.q) and asks the framework
        // android.app.OplusNotificationManager.isNumbadgeSupport(String, int). The framework class is not
        // obfuscated, so hook it there (same approach as BadgeAll v1.3).
        runCatching {
            val onm = Class.forName(FRAMEWORK_NOTIFICATION_MANAGER, false, loader)
            val n = hookSupport(onm, "isNumbadgeSupport", "frameworkSupport")
            total += n
            HookLog.i(TAG, "[notificationmanager] isNumbadgeSupport hooked x$n")
        }.onFailure { HookLog.w(TAG, "[notificationmanager] OplusNotificationManager.isNumbadgeSupport unavailable", it) }
        // Older builds: NotificationBackend.isNumBadgeSupportForPackage.
        runCatching {
            val backend = Class.forName("com.oplus.notificationmanager.NotificationBackend", false, loader)
            val n = hookSupport(backend, "isNumBadgeSupportForPackage", "support")
            total += n
            HookLog.i(TAG, "[notificationmanager] (legacy) isNumBadgeSupportForPackage hooked x$n")
        }.onFailure { HookLog.i(TAG, "[notificationmanager] (legacy) NotificationBackend not present: ${it.javaClass.simpleName}") }
        if (total == 0) HookLog.w(TAG, "[notificationmanager] no number badge support method hooked (app version changed?)")
    }

    fun hookLauncher(loader: ClassLoader) {
        // Older launchers: FeatureOption.isAllSupportNumBadge(), only when the class still exists.
        runCatching {
            val fo = runCatching { Class.forName("com.android.common.config.FeatureOption", false, loader) }.getOrNull()
                ?: return@runCatching
            val methods = fo.declaredMethods.filter { it.name == "isAllSupportNumBadge" && it.parameterTypes.isEmpty() }
            methods.forEachIndexed { i, m ->
                ModernHookRegistry.installFast("$TAG:allSupport$i", m) { chain -> if (enabled()) true else chain.proceed() }
            }
            HookLog.i(TAG, "[launcher] (legacy) isAllSupportNumBadge hooked x${methods.size}")
        }.onFailure { HookLog.w(TAG, "[launcher] legacy FeatureOption hook failed", it) }
        runCatching {
            val info = loader.loadClass("com.android.launcher3.dot.OplusDotInfo")
            val fakeField = info.getDeclaredField("mIsFakeNumberBadge").apply { isAccessible = true }
            val showNumber = info.getMethod("showBadgeNumber")
            val totalCount = info.getMethod("getTotalCount")
            fun numberMode(dot: Any) = showNumber.invoke(dot) == true
            fun total(dot: Any) = totalCount.invoke(dot) as? Int ?: 0

            // Use the instance flag only (not the overseas build flag) so the count-from-notifications path runs.
            info.declaredMethods.filter { it.name == "isFakeNumberBadge" && it.parameterTypes.isEmpty() }
                .also { HookLog.i(TAG, "[launcher] isFakeNumberBadge hooked x${it.size}") }
                .forEachIndexed { i, m ->
                    ModernHookRegistry.installFast("$TAG:fake$i", m) { chain ->
                        val dot = chain.thisObject
                        if (!enabled() || dot == null) chain.proceed() else fakeField.getBoolean(dot)
                    }
                }
            // Number mode but the app reported 0 → show the notification count.
            info.declaredMethods.filter { it.name == "getNumberCount" && it.parameterTypes.isEmpty() }
                .also { HookLog.i(TAG, "[launcher] getNumberCount hooked x${it.size}") }
                .forEachIndexed { i, m ->
                    ModernHookRegistry.installFast("$TAG:count$i", m) { chain ->
                        val result = chain.proceed()
                        val dot = chain.thisObject
                        if (!enabled() || dot == null || (result as? Int ?: 0) > 0) return@installFast result
                        runCatching { if (numberMode(dot)) total(dot).takeIf { it > 0 } else null }.getOrNull() ?: result
                    }
                }
            info.declaredMethods.filter { it.name == "canShowBadgeNumber" && it.parameterTypes.isEmpty() }
                .also { HookLog.i(TAG, "[launcher] canShowBadgeNumber hooked x${it.size}") }
                .forEachIndexed { i, m ->
                    ModernHookRegistry.installFast("$TAG:canShow$i", m) { chain ->
                        val result = chain.proceed()
                        val dot = chain.thisObject
                        if (!enabled() || dot == null || result != false) return@installFast result
                        if (runCatching { numberMode(dot) && total(dot) > 0 }.getOrDefault(false)) true else result
                    }
                }
        }.onFailure { HookLog.w(TAG, "Launcher number badge hook unavailable", it) }
    }
}
