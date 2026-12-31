// Ported from OruviaX (https://github.com/MiToverG422/OruviaX), scopes/ThemeClientCurrent.kt,
// commit fda9e95. Copyright (C) MiToverG422. Licensed under AGPL-3.0; see third_party/oruviax.
// Changed for ONextBox: cached DexKit targets, reversible hook activation and module log.
package com.mi.onextbox.lsp

import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import com.mi.onextbox.lsp.compat.ModernReflect
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean
import org.luckypray.dexkit.DexKitBridge

/**
 * Theme store 17.27.00beta2 reads the VIP state from a local snapshot and inlines the
 * getters that [ThemeStoreHooker] replaces. Client side only: no account, token or network
 * change, and unknown shapes keep the native behaviour.
 */
internal object ThemeStoreSnapshotHooker {
    private const val TAG = "ONextBox-ThemeStore"
    private const val VIP_DTO = "com.oppo.cdo.card.theme.dto.vip."
    private const val READER = "reader"
    private const val CALLERS = "callers"
    private const val ABSENT = "absent"
    private val snapshotTypes = listOf("VipUserDto", "VipConfigDto", "VipRightDto", "VipLeadInfoDto").map { VIP_DTO + it }

    // Getters that are already hooked, but whose callers may have inlined the original body.
    private val getters = mapOf(
        VIP_DTO + "VipUserDto" to listOf("getVipStatus", "getVipDays"),
        "com.oppo.cdo.card.theme.dto.page.WeatherPageResponseDto" to listOf("getVipStatus"),
        "com.oppo.cdo.theme.domain.dto.response.ResourceItemDto" to listOf("getIsVip", "getIsVipAvailable"),
        "com.oppo.cdo.theme.domain.dto.response.PublishProductItemDto" to listOf("getPrice", "getIsVipAvailable"),
    )

    fun hook(loader: ClassLoader, apkPath: String) {
        SystemUiHookActivation.installReversible(
            "$TAG:snapshot", setOf(ThemeStoreSettings.ENABLED), enabled = ThemeStoreSettings::enabledXposed,
        ) {
            runCatching { install(loader, apkPath) }
                .onFailure { HookLog.w(TAG, "VIP snapshot reader unavailable; native behavior retained", it) }
        }
    }

    private fun install(loader: ClassLoader, apkPath: String) {
        val targets = HostDexMetadata.methods(loader, apkPath, "theme-store-snapshot", "theme-snapshot:v1") { resolve(it, loader) }
        val read = targets[READER]?.singleOrNull()
        if (read == null) {
            HookLog.i(TAG, "No VIP snapshot reader in this theme store version")
            return
        }
        val user = read.declaringClass.declaredFields.single {
            !Modifier.isStatic(it.modifiers) && it.type.name == snapshotTypes.first()
        }.apply { isAccessible = true }
        val reached = AtomicBoolean()
        ModernHookRegistry.installFast("$TAG:snapshot-reader", read) { chain ->
            if (!ThemeStoreSettings.enabledXposed() || chain.thisObject == null ||
                !runCatching { user.get(chain.thisObject) != null }.getOrDefault(false)) chain.proceed()
            else {
                if (reached.compareAndSet(false, true)) HookLog.i(TAG, "VIP snapshot reader reached")
                true
            }
        }
        var deoptimized = 0
        targets[CALLERS].orEmpty().forEach { method ->
            runCatching { if (ModernHookRuntime.requireModule().deoptimize(method)) deoptimized++ }
                .onFailure { HookLog.w(TAG, "VIP caller deoptimization failed", it) }
        }
        HookLog.i(TAG, "VIP snapshot reader hook installed; $deoptimized callers deoptimized")
    }

    private fun resolve(dex: DexKitBridge, loader: ClassLoader): Map<String, Array<Method>> {
        val installed = getters.flatMap { (name, names) ->
            val type = ModernReflect.findClassIfExists(name, loader) ?: return@flatMap emptyList()
            type.declaredMethods.filter { it.name in names && it.parameterCount == 0 && instance(it) }
        }
        // Remember a negative answer as well, so older versions are not scanned on every start.
        val read = reader(dex, loader) ?: return mapOf(ABSENT to installed.take(1).toTypedArray())
        val targets = installed + read
        val callers = targets.mapNotNull { dex.getMethodData(it) }.flatMap { it.callers }.filter { it.isMethod }
            .distinctBy { it.descriptor }.mapNotNull { runCatching { it.getMethodInstance(loader) }.getOrNull() }
            .filter { it !in targets && !Modifier.isAbstract(it.modifiers) && !Modifier.isNative(it.modifiers) }
        return mapOf(READER to arrayOf(read), CALLERS to callers.toTypedArray())
    }

    private fun reader(dex: DexKitBridge, loader: ClassLoader): Method? {
        val name = dex.findMethod { matcher { usingStrings("VipObserverSlice(vipUser=") } }.filter {
            it.className.startsWith("com.nearme.themespace.account.") && it.name == "toString" &&
                it.paramCount == 0 && it.returnTypeName == "java.lang.String"
        }.map { it.className }.distinct().singleOrNull() ?: return null
        val owner = ModernReflect.findClassIfExists(name, loader) ?: return null
        val fields = owner.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }.map { it.type.name }
        if (fields.size != snapshotTypes.size || fields.toSet() != snapshotTypes.toSet() ||
            owner.declaredConstructors.none { it.parameterTypes.map { type -> type.name } == snapshotTypes }) return null
        val read = owner.declaredMethods.singleOrNull {
            it.parameterCount == 0 && it.returnType == Boolean::class.javaPrimitiveType && instance(it)
        } ?: return null
        return read.takeIf {
            dex.getMethodData(it)?.invokes.orEmpty().any { call ->
                call.className == snapshotTypes.first() && call.name == "getVipStatus" &&
                    call.paramCount == 0 && call.returnTypeName == "int"
            }
        }
    }

    private fun instance(method: Method) = !method.isBridge && !method.isSynthetic &&
        !Modifier.isStatic(method.modifiers) && !Modifier.isAbstract(method.modifiers)
}
