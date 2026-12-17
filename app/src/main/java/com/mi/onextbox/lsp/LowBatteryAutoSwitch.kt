package com.mi.onextbox.lsp

import android.content.Intent
import android.os.Handler
import com.mi.onextbox.lsp.compat.HookConfigSnapshot
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal object LowBatteryAutoSwitch {
    const val KEY = "battery_block_low_level_auto_super"

    // R8 renames AutoSwitchCenter per Battery build. Each row: class, intent handler name.
    //   older build: ba.e (z is private, handler d)   ColorOS 17.0.2.301 build: b9 (z is public final, handler c)
    private val CANDIDATES = listOf("ba.e" to "d", "b9" to "c")

    fun hook(loader: ClassLoader) {
        runCatching {
            val (threshold, evaluate) = CANDIDATES.firstNotNullOfOrNull { (name, handler) ->
                runCatching { resolve(loader, name, handler) }.getOrNull()
            } ?: error("AutoSwitchCenter not found in ${CANDIDATES.map { it.first }}")
            ModernHookRegistry.installFast("battery:auto-super:threshold", threshold, XposedInterface.Hooker { chain ->
                if (HookConfigSnapshot.boolean(KEY, false) == true) false else chain.proceed()
            })
            ModernHookRuntime.requireModule().deoptimize(evaluate)
        }.onFailure { HookLog.w("BatteryAutoSwitch", "Automatic low-level transition unavailable", it) }
    }

    private fun resolve(loader: ClassLoader, name: String, handler: String): Pair<Method, Method> {
        val center = loader.loadClass(name)
        val threshold = center.getDeclaredMethod("z")
        val evaluate = center.getDeclaredMethod("v")
        require(!Modifier.isStatic(threshold.modifiers) && threshold.returnType == Boolean::class.javaPrimitiveType)
        require(evaluate.returnType == Void.TYPE &&
            center.getDeclaredMethod("w", Handler::class.java).returnType == Void.TYPE &&
            center.getDeclaredMethod(handler, Int::class.javaPrimitiveType, Intent::class.java).returnType == Void.TYPE)
        return threshold to evaluate
    }
}
