package com.mi.onextbox.lsp

import android.graphics.Matrix
import com.mi.onextbox.lsp.LspConfig.LauncherFeature
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import com.mi.onextbox.lsp.compat.ModernReflect
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Keeps the app window on its icon when apps open and close on a landscape home.
 *
 * The launcher converts every window rectangle between "home" and "window" coordinates. On a phone it always takes
 * the home as portrait, so with a home that really is in landscape the window was turned by 90 degrees: it grew and
 * shrank at (y, width - x) and was cut at the short side, while the icon flew to the right place.
 */
internal object LauncherLandscapeAppMotion {
    private const val TAG = "LauncherLandscapeMotion"
    private const val HELPER = "com.android.launcher3.anim.OplusLauncherAppTransitionHelper"
    private const val CREATORS = "com.android.launcher3.anim.engine.creator"

    /** Only animations between an app and its icon. Recents has its own turned layout and keeps the stock conversion. */
    private val animation = ThreadLocal<Boolean>()

    fun hook(loader: ClassLoader) {
        SystemUiHookActivation.installReversible(
            "launcher:landscape-app-motion", setOf(LauncherFeature.HomeRotation.key),
            enabled = { LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.HomeRotation) },
            legacyTarget = { false },
        ) { install(loader) }
    }

    private fun install(loader: ClassLoader) = runCatching {
        val convert = LauncherDexResolver.method(loader, "landscape-window-to-home") { dex ->
            dex.findMethod { matcher {
                usingStrings("applyWindowToHomeRotation: mDp is null, skip")
                returnType = "void"
                paramTypes(Matrix::class.java.name)
            } }.single()
        }
        val scopes = buildList {
            ModernReflect.findClass(HELPER, loader).declaredMethods
                .filterTo(this) { it.name == "startAppLaunchWindowAnim" || it.name == "startAppCloseWindowAnim" }
            for (name in listOf("SwipeToHomeAnimCreator", "SwipeToClientHomeAnimCreator", "SwipeBreakLaunchAnimCreator"))
                ModernReflect.findClassIfExists("$CREATORS.$name\$Companion", loader)?.declaredMethods
                    ?.filterTo(this) { it.name.startsWith("buildSpringAnimation") || it.name == "buildBreakOpenAnimation" }
        }.filterNot { it.isSynthetic || Modifier.isAbstract(it.modifiers) }
        check(scopes.isNotEmpty()) { "No app animation found" }
        scopes.forEachIndexed { index, method ->
            install("scope:$index", method) { chain ->
                val previous = animation.get()
                animation.set(true)
                try { chain.proceed() } finally {
                    if (previous == null) animation.remove() else animation.set(previous)
                }
            }
        }
        // The simulator also turns its own window matrix with this method; that one has to stay as it is.
        val own = convert.declaringClass.declaredFields
            .filter { it.type == Matrix::class.java && !Modifier.isStatic(it.modifiers) }
            .onEach { it.isAccessible = true }
        install("convert", convert) { chain ->
            val matrix = chain.getArg(0) as? Matrix
            if (animation.get() != true || matrix == null || !LauncherLandscapeLayout.launcherLandscape() ||
                own.any { it.get(chain.thisObject) === matrix }) return@install chain.proceed()
            val before = Matrix(matrix)
            val result = chain.proceed()
            if (turned(FloatArray(9).also(matrix::getValues))) {
                matrix.set(before)
                HookLog.i(TAG, "App window follows its icon in landscape")
            }
            result
        }
        HookLog.i(TAG, "Landscape app motion ready: ${scopes.joinToString { "${it.declaringClass.simpleName}.${it.name}" }}")
    }.onFailure { HookLog.w(TAG, "Landscape app motion unavailable", it) }.let { }

    /** Whether the 3x3 matrix values contain a rotation. */
    internal fun turned(values: FloatArray): Boolean =
        values[Matrix.MSKEW_X] != 0f || values[Matrix.MSKEW_Y] != 0f || values[Matrix.MSCALE_X] < 0f

    private fun install(name: String, method: Method, body: (XposedInterface.Chain) -> Any?) {
        method.isAccessible = true
        ModernHookRegistry.installFast("$TAG:$name", method, XposedInterface.Hooker { body(it) })
        ModernHookRuntime.requireModule().deoptimize(method)
    }
}
