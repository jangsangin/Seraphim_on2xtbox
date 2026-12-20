package com.mi.onextbox.lsp

import android.os.CountDownTimer
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal object PhoneManagerCountdownHooker {
    private const val TAG = "ONextBox-PhoneManager"
    private const val OWNER = "com.oplus.phonemanager.common.DialogCrossActivity"
    private const val DATA = "com.oplus.phonemanager.common.entity.DialogCrossData"

    fun hook(loader: ClassLoader, apkPath: String) {
        SystemUiHookActivation.installReversible(
            "phone-manager:countdown", setOf(PhoneManagerSettings.ENABLED),
            enabled = PhoneManagerSettings::isEnabledXposed,
            legacyTarget = { isCountdownTick(it) },
        ) { install(loader, apkPath) }
    }

    private fun install(loader: ClassLoader, apkPath: String) {
        val key = "$TAG:countdown@${System.identityHashCode(loader)}"
        runCatching {
            val target = resolve(loader, apkPath)
            ModernHookRegistry.installFast(key, target, XposedInterface.Hooker { chain ->
                val timer = chain.thisObject as? CountDownTimer
                if (timer == null) {
                    chain.proceed()
                } else {
                    PhoneManagerCountdownRules.tick(
                        enabled = PhoneManagerSettings.isEnabledXposed(),
                        complete = { timer.onFinish() },
                        cancel = { timer.cancel() },
                        failure = { HookLog.w(TAG, "Unable to finish dialog countdown", it) },
                        original = { chain.proceed() },
                    )
                }
            })
            HookLog.i(TAG, "Dialog countdown hook installed: ${target.declaringClass.name}")
        }.onFailure {
            ModernHookRegistry.unhook(key)
            HookLog.w(TAG, "Dialog countdown hook unavailable; stock behavior retained", it)
        }
    }

    // ColorOS 17.0.2: initCountdown was inlined into onCreate and the timer became a top-level
    // obfuscated class (oj1), so neither the method nor the "$OWNER$..." inner class exists any more.
    // Resolve the timer by structure: any CountDownTimer built by an OWNER method that passes validate().
    private fun isCountdownTick(member: java.lang.reflect.Executable): Boolean {
        if (member.name != "onTick" || member.parameterCount != 1) return false
        val type = member.declaringClass
        return CountDownTimer::class.java.isAssignableFrom(type) && type.declaredFields.any { it.type.name == OWNER }
    }

    private fun resolve(loader: ClassLoader, apkPath: String): Method {
        val owner = HostClassLookup.load(OWNER, false, loader)
        val data = HostClassLookup.load(DATA, false, loader)
        val direct = runCatching {
            validate(HostClassLookup.load("$OWNER\$initCountdown\$2", false, loader), owner, data)
        }.getOrNull()
        if (direct != null) return direct
        return HostDexMetadata.methods(loader, apkPath, "phone-manager-countdown", "v2") { dex ->
            val methods = dex.findMethod {
                matcher { declaredClass = OWNER }
            }
            val method = methods.asSequence()
                .flatMap { it.invokes.asSequence() }
                .filter { it.name == "<init>" }
                .map { it.className }
                .filterNot { it.startsWith("android.") || it.startsWith("java.") || it.startsWith("kotlin.") || it.startsWith("androidx.") }
                .distinct()
                .mapNotNull { name ->
                    runCatching { validate(HostClassLookup.load(name, false, loader), owner, data) }.getOrNull()
                }
                .distinct()
                .single()
            mapOf("tick" to arrayOf(method))
        }.getValue("tick").single()
    }

    private fun validate(timer: Class<*>, owner: Class<*>, data: Class<*>): Method {
        require(timer.superclass == CountDownTimer::class.java)
        require(timer.declaredFields.any { it.type == owner && !Modifier.isStatic(it.modifiers) })
        require(timer.declaredConstructors.any { constructor ->
            constructor.parameterTypes.contains(owner) && constructor.parameterTypes.contains(data)
        })
        val finish = timer.getDeclaredMethod("onFinish")
        require(finish.returnType == Void.TYPE && !Modifier.isStatic(finish.modifiers))
        return timer.getDeclaredMethod("onTick", Long::class.javaPrimitiveType).also {
            require(it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers))
        }
    }
}
