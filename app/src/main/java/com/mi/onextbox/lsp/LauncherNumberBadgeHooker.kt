package com.mi.onextbox.lsp

import com.mi.onextbox.lsp.LspConfig.LauncherFeature
import com.mi.onextbox.lsp.compat.HookConfigSnapshot
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernReflect
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Number badges for every app (ColorOS 17), matching BadgeAll v1.3.
 *
 * Stock only shows number badges for apps that report a count themselves and are on the supported list.
 * - com.oplus.notificationmanager: NotificationBackend.isNumBadgeSupportForPackage → true, so the
 *   badge settings no longer treat apps as "unsupported" in number mode.
 * - com.android.launcher (OplusDotInfo, not obfuscated): in number mode, fall back to the notification
 *   count when the app reported no number.
 * Turning the switch off leaves the stock behaviour untouched.
 */
internal object LauncherNumberBadgeHooker {
    private const val TAG = "LauncherNumberBadge"
    private const val BACKEND = "com.oplus.notificationmanager.NotificationBackend"
    private const val QUERY = "isNumBadgeSupportForPackage"
    private const val FRAMEWORK_QUERY =
        "Landroid/app/OplusNotificationManager;->isNumbadgeSupport(Ljava/lang/String;I)Z"
    private const val FRAMEWORK_NOTIFICATION_MANAGER = "android.app.OplusNotificationManager"

    private fun enabled() = HookConfigSnapshot.boolean(LauncherFeature.AllNumberBadge.key, false)
        ?: LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.AllNumberBadge)

    fun hookNotificationManager(loader: ClassLoader, apkPath: String) {
        SystemUiHookActivation.installReversible("launcher:notification-number-badge", setOf(LauncherFeature.AllNumberBadge.key),
            ::enabled, { it.declaringClass.name == BACKEND && it.name == QUERY }) {
            notificationTargets(loader, apkPath).forEachIndexed { i, method ->
                val hook = io.github.libxposed.api.XposedInterface.Hooker { chain ->
                    if (enabled()) true else chain.proceed()
                }
                ModernHookRegistry.installFastMigrating("$TAG:support$i", method, 0, hook)
            }
            // BadgeAll v1.3: the framework query the backend asks is not obfuscated, so hook it as well.
            // Independent of the backend lookup above; either one alone lifts the "unsupported" state.
            runCatching {
                val framework = Class.forName(FRAMEWORK_NOTIFICATION_MANAGER, false, loader)
                val methods = framework.declaredMethods.filter {
                    it.name == "isNumbadgeSupport" && it.returnType == Boolean::class.javaPrimitiveType
                }
                methods.forEachIndexed { i, method ->
                    val hook = io.github.libxposed.api.XposedInterface.Hooker { chain ->
                        if (enabled()) true else chain.proceed()
                    }
                    ModernHookRegistry.installFastMigrating("$TAG:frameworkSupport$i", method, 0, hook)
                }
                HookLog.i(TAG, "[notificationmanager] isNumbadgeSupport hooked x${methods.size}")
            }.onFailure { HookLog.w(TAG, "[notificationmanager] OplusNotificationManager.isNumbadgeSupport unavailable", it) }
        }
    }

    private fun notificationTargets(loader: ClassLoader, apkPath: String): List<Method> {
        val named = ModernReflect.findClassIfExists(BACKEND, loader)?.declaredMethods.orEmpty().filter {
            it.name == QUERY && it.returnType == Boolean::class.javaPrimitiveType
        }
        if (named.isNotEmpty()) return named

        // 17.100.022 obfuscates the backend and reverses the uid/package parameters.
        // Resolve only its read path, leaving the service and configuration writers untouched.
        val targets = HostDexMetadata.methods(loader, apkPath, "launcher-number-badge", "support-v1") { dex ->
            val reader = dex.findMethod {
                matcher {
                    usingStrings("isNumSupportForPackageConfig: use default config for pkg=")
                    paramCount = 2
                    returnType = "boolean"
                }
            }.single { candidate ->
                !Modifier.isStatic(candidate.modifiers) &&
                    isBackendReader(candidate.paramTypeNames, candidate.invokes.map { it.descriptor })
            }
            mapOf("support" to arrayOf(reader.getMethodInstance(loader)))
        }
        return targets.getValue("support").toList()
    }

    internal fun isBackendReader(parameters: List<String>, calls: List<String>): Boolean =
        (parameters == listOf("int", "java.lang.String") || parameters == listOf("java.lang.String", "int")) &&
            FRAMEWORK_QUERY in calls

    fun hookLauncher(loader: ClassLoader) = SystemUiHookActivation.installReversible(
        "launcher:number-badge", setOf(LauncherFeature.AllNumberBadge.key), ::enabled,
        legacyTarget = { it.declaringClass.name == "com.android.launcher3.dot.OplusDotInfo" &&
            it.name in setOf("isFakeNumberBadge", "getNumberCount", "canShowBadgeNumber") },
    ) {
        // Older launchers: FeatureOption.isAllSupportNumBadge(), only when the class still exists (BadgeAll v1.3).
        runCatching {
            val option = runCatching { Class.forName("com.android.common.config.FeatureOption", false, loader) }.getOrNull()
                ?: return@runCatching
            val methods = option.declaredMethods.filter { it.name == "isAllSupportNumBadge" && it.parameterTypes.isEmpty() }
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
                .forEachIndexed { i, m ->
                    ModernHookRegistry.installFast("$TAG:fake$i", m) { chain ->
                        val dot = chain.thisObject
                        if (!enabled() || dot == null) chain.proceed() else fakeField.getBoolean(dot)
                    }
                }
            // Number mode but the app reported 0 → show the notification count.
            info.declaredMethods.filter { it.name == "getNumberCount" && it.parameterTypes.isEmpty() }
                .forEachIndexed { i, m ->
                    ModernHookRegistry.installFast("$TAG:count$i", m) { chain ->
                        val result = chain.proceed()
                        val dot = chain.thisObject
                        if (!enabled() || dot == null || (result as? Int ?: 0) > 0) return@installFast result
                        runCatching { if (numberMode(dot)) total(dot).takeIf { it > 0 } else null }.getOrNull() ?: result
                    }
                }
            info.declaredMethods.filter { it.name == "canShowBadgeNumber" && it.parameterTypes.isEmpty() }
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
