package com.mi.onextbox.lsp

import android.animation.ValueAnimator
import android.content.res.Resources
import android.graphics.RectF
import com.mi.onextbox.lsp.LauncherHyperMotionProfile.Direction
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import com.mi.onextbox.lsp.LauncherHyperMotionProfile as Profile
import com.mi.onextbox.lsp.LauncherHyperMotionSettings as Settings

/** HyperOS-style motion. Switches and sliders are read live; only the master switch adds or removes hooks. */
internal object LauncherHyperMotionHooker {
    private const val TAG = "LauncherHyperMotion"
    private const val TYPE = "com.oplus.animation.core.controller.AnimationType"
    private val FLOAT = Float::class.javaPrimitiveType!!
    private val logged = ConcurrentHashMap.newKeySet<String>()

    fun hook(loader: ClassLoader) {
        SystemUiHookActivation.installReversible(
            "launcher:hyper-motion", setOf(Settings.ENABLED), enabled = { Settings.active() },
        ) { late ->
            logged.clear()
            // One missing target must not take the other two features down.
            attempt("Widget stack") { LauncherHyperStackMotion.install(loader, late) }
            attempt("Home depth") { hookDepth(loader) }
            attempt("App window springs") { hookWindow(loader) }
        }
    }

    private fun attempt(name: String, action: () -> Unit) {
        runCatching(action).onSuccess { HookLog.i(TAG, "$name ready") }
            .onFailure { HookLog.w(TAG, "$name unavailable; stock motion retained", it) }
    }

    private fun once(message: String) { if (logged.add(message)) HookLog.i(TAG, message) }

    private fun direction(type: Any?): Direction? = (type as? Enum<*>)?.let { Profile.direction(it.name) }

    private fun deoptimize(method: Method) {
        runCatching { ModernHookRuntime.requireModule().deoptimize(method) }
            .onFailure { HookLog.w(TAG, "Deoptimization unavailable: ${method.name}", it) }
    }

    /** The spring setter takes (channel, stiffness, damping ratio) once per channel before each animation. */
    private fun hookWindow(loader: ClassLoader) {
        val type = loader.loadClass(TYPE)
        val spring = loader.loadClass("com.android.launcher3.anim.OplusLauncherAppTransitionHelper")
            .getDeclaredField("mAppTransitionAnim").type
        val setter = spring.declaredMethods.single { method ->
            val params = method.parameterTypes
            method.returnType == Void.TYPE && params.size == 3 && params[0].isEnum &&
                params[0].name.endsWith("SpringChannel") && params[1] == FLOAT && params[2] == FLOAT
        }
        val kind = spring.declaredFields.single { it.type == type }.apply { isAccessible = true }
        // Set while a closing window is opened again.
        val reversed = runCatching { spring.getDeclaredField("D0") }.getOrNull()
            ?.takeIf { it.type == Boolean::class.javaPrimitiveType }?.apply { isAccessible = true }
        val target = runCatching { spring.getDeclaredField("e") }.getOrNull()
            ?.takeIf { it.type == RectF::class.java }?.apply { isAccessible = true }
        if (reversed == null || target == null) HookLog.w(TAG, "Spring details changed; using the screen centre")

        ModernHookRegistry.installFast("$TAG:window", setter) { chain ->
            // The iOS transitions own these springs while they are on.
            if (!Settings.active(Settings.WINDOW) || LauncherIosMotionSettings.active()) return@installFast chain.proceed()
            val owner = chain.thisObject
            var direction = direction(kind.get(owner)) ?: return@installFast chain.proceed()
            if (reversed?.getBoolean(owner) == true) direction = Direction.Opening
            val height = Resources.getSystem().displayMetrics.heightPixels
            val targetY = (target?.get(owner) as? RectF)?.takeIf { height > 0 }?.let { it.centerY() / height.toDouble() } ?: .5
            val spec = Profile.window((chain.getArg(0) as Enum<*>).name, direction, targetY, Settings.value(Settings.speed))
                ?: return@installFast chain.proceed()
            once("Window springs applied: $direction")
            chain.proceed(arrayOf(chain.getArg(0), spec.stiffness, spec.damping))
        }
        // Callers: the static setup that takes the animation itself, and the one that copies saved parameters.
        spring.declaredMethods.filter { method ->
            val params = method.parameterTypes
            method.returnType == Void.TYPE && params.isNotEmpty() && !Modifier.isAbstract(method.modifiers) &&
                (params[0] == spring || (params.size == 1 && !params[0].isPrimitive))
        }.forEach(::deoptimize)
    }

    private fun hookDepth(loader: ClassLoader) {
        val type = loader.loadClass(TYPE)
        // Home content parameters: a spring (used for blur) and the scale while an app is open.
        val params = LauncherDexResolver.method(loader, "hyper-content-params-v1") { dex ->
            val holder = dex.findMethod { matcher { name = "toString"; usingStrings("ContentAnimParams(spring=") } }.single().className
            dex.findMethod { matcher { returnType = holder; paramTypes(type.name) } }.single()
        }
        val holder = params.returnType
        val scale = holder.declaredFields.single { !Modifier.isStatic(it.modifiers) && it.type == FLOAT }.apply { isAccessible = true }
        val spring = holder.declaredFields.single { !Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }.apply { isAccessible = true }
        val newSpring = spring.type.getDeclaredConstructor(FLOAT, FLOAT).apply { isAccessible = true }
        // Two methods return {stiffness, damping}; the one for the scale also looks at the animation speed setting.
        val scaleSpring = LauncherDexResolver.method(loader, "hyper-content-scale-spring-v1") { dex ->
            dex.findMethod { matcher { returnType = "float[]"; paramTypes(type.name) } }
                .single { method -> method.usingFields.any { it.field.name == "sSpeedLevel" } }
        }

        ModernHookRegistry.installFast("$TAG:depth-params", params) { chain ->
            val result = chain.proceed()
            val direction = direction(chain.getArg(0))
            if (result != null && direction != null && Settings.active(Settings.DEPTH)) {
                val spec = Profile.depthBlurSpring(direction, Settings.value(Settings.speed))
                scale.setFloat(result, Settings.value(Settings.depthScale) / 100f)
                spring.set(result, newSpring.newInstance(spec.stiffness, spec.damping))
            }
            result
        }
        ModernHookRegistry.installFast("$TAG:depth-scale", scaleSpring) { chain ->
            if (direction(chain.getArg(0)) == null || !Settings.active(Settings.DEPTH)) return@installFast chain.proceed()
            val spec = Profile.depthScaleSpring(Settings.value(Settings.speed))
            val duration = ValueAnimator.getDurationScale() // Same correction as the stock method.
            once("Home depth applied")
            floatArrayOf(if (duration > 0f) spec.stiffness / (duration * duration) else spec.stiffness, spec.damping)
        }
        scaleSpring.declaringClass.declaredMethods.filter {
            it.returnType == Void.TYPE && it.parameterCount >= 3 && !Modifier.isAbstract(it.modifiers)
        }.forEach(::deoptimize)
    }
}
