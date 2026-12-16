package com.mi.onextbox.lsp

import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import com.mi.onextbox.lsp.compat.ModernReflect as Reflect
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Changes native material inputs; ViewRootManager still owns blur, corners and animation. */
internal class FluidCloudExpandedMaterialHooks(
    private val enabled: () -> Boolean,
    private val logged: (String, String) -> Unit,
    private val report: (String, Throwable) -> Unit,
) {
    private val scope = FluidCloudExpandedBuildScope()
    private val backgrounds = WeakHashMap<View, WeakReference<Drawable>>()
    /** InstantContainer field holding the native outer background view ("g" before 17.99, then "h"). */
    @Volatile private var backgroundField = "g"

    fun captureReloadState(): Array<Array<Any>> = backgrounds.mapNotNull { (view, drawable) ->
        drawable.get()?.let { arrayOf<Any>(view, it) }
    }.toTypedArray()

    fun restoreReloadState(saved: Any?) {
        (saved as? Array<*>)?.forEach { item ->
            val values = item as? Array<*> ?: return@forEach
            val view = values.getOrNull(0) as? View ?: return@forEach
            val background = values.getOrNull(1) as? Drawable ?: return@forEach
            backgrounds[view] = WeakReference(background)
        }
    }

    fun install(loader: ClassLoader, prefix: String) = runCatching {
        val params = Reflect.findClass("com.oplus.graphics.OplusBlurParam", loader)
            .getDeclaredMethod("setMaterialParams", Int::class.javaPrimitiveType,
                FloatArray::class.java, FloatArray::class.java)
        ModernHookRegistry.installFast("ONextBox-FluidMaterial:expanded:params", params, XposedInterface.Hooker { chain ->
            val style = scope.current
            val blend = chain.getArg(1) as? FloatArray
            val mix = chain.getArg(2) as? FloatArray
            if (!FluidCloudExpandedMaterialRules.shouldReplaceParams(style != null, chain.getArg(0) as Int,
                    blend?.size, mix?.size)) return@Hooker chain.proceed()
            val args = chain.args.toTypedArray()
            // The overlay does not change card_background_blend_color_old. Retain it on
            // legacy blur devices while replacing the shared mix color in both branches.
            if (style?.modernBlur == true) args[1] = FluidCloudExpandedMaterialRules.rgba(
                FluidCloudExpandedMaterialRules.BLEND_COLOR)
            args[2] = FluidCloudExpandedMaterialRules.rgba(FluidCloudExpandedMaterialRules.MIX_COLOR)
            val result = chain.proceed(args)
            logged("expanded:params:${style?.modernBlur}",
                "Expanded native material uses Pui color inputs; modernBlur=${style?.modernBlur}")
            result
        })
        ModernHookRuntime.requireModule().deoptimize(params)

        val plugin = FluidCloudMaterialRules.PLUGIN_PACKAGE
        val root = Reflect.findClass("com.oplus.view.ViewRootManager", loader)
        val overlay = Reflect.findClassIfExists("$plugin.seedling.card.ui.view.CardGradientOverlayView", loader)
        // 플러그인 업데이트마다 난독화 이름이 바뀌므로(17.99: com.heytap.log.nx.obus.a.b → r8.t41.l)
        // 알려진 소유 클래스 안에서 이름 대신 (View, ViewRootManager[, Overlay]) 모양으로 찾는다.
        val builder = FluidCloudExpandedMaterialRules.BUILDER_OWNERS.firstNotNullOfOrNull { owner ->
            Reflect.findClassIfExists(owner, loader)?.let { findBuilder(it, root, overlay) }
        } ?: throw NoSuchMethodException(
            "expanded background builder (View, ViewRootManager) in ${FluidCloudMaterialRules.PLUGIN_PACKAGE} " +
                FluidCloudExpandedMaterialRules.BUILDER_OWNERS.joinToString(),
        )
        val separateOverlay = builder.parameterCount == 3
        val r8Layout = builder.declaringClass.name.startsWith(FluidCloudExpandedMaterialRules.R8_PACKAGE)
        backgroundField = if (r8Layout) "h" else "g"
        logged("expanded:builder:${builder.declaringClass.name}.${builder.name}",
            "Expanded background builder: ${builder.declaringClass.name}.${builder.name} (${builder.parameterCount} args)")
        val gradientClass: Class<*> = if (separateOverlay) {
            overlayGradientType(requireNotNull(overlay))
                ?: Reflect.findClass("$plugin.seedling.card.ui.view.f", loader)
        } else Reflect.findClass("$plugin.seedling.util.d", loader)
        val gradient = if (separateOverlay) null else gradientClass.declaredConstructors.single {
            it.parameterCount == 4 && it.parameterTypes.take(3).all { type -> type == Int::class.javaPrimitiveType }
        }
        val blurModeOwner = FluidCloudExpandedMaterialRules.blurModeOwners(separateOverlay)
            .firstOrNull { name ->
                Reflect.findClassIfExists(name, loader)?.let { owner ->
                    runCatching { owner.getDeclaredField("a") }.getOrNull()
                        ?.let { java.lang.reflect.Modifier.isStatic(it.modifiers) }
                } == true
            } ?: throw ClassNotFoundException("expanded blur mode owner")
        if (separateOverlay) {
            val draw = gradientClass.getDeclaredMethod("draw", android.graphics.Canvas::class.java)
            ModernHookRegistry.installFast("$prefix:expanded:overlayDraw", draw, XposedInterface.Hooker { chain ->
                var owner = (chain.thisObject as Drawable).callback
                while (owner is Drawable) owner = owner.callback
                if (owner is View && (overlay?.isInstance(owner) == true || isBackgroundHost(owner)) && enabled()) {
                    logged("expanded:overlay", "Expanded card gradient omitted over notification material")
                    null
                } else chain.proceed()
            })
        } else ModernHookRegistry.installFast("$prefix:expanded:gradient", requireNotNull(gradient), XposedInterface.Hooker { chain ->
            if (scope.current == null) return@Hooker chain.proceed()
            val args = chain.args.toTypedArray()
            repeat(3) { args[it] = FluidCloudExpandedMaterialRules.GRADIENT_COLOR }
            chain.proceed(args)
        })

        ModernHookRegistry.installFast("$prefix:background", builder, XposedInterface.Hooker { chain ->
            val view = chain.getArg(0) as? View
            val use = enabled() && view != null && isBackgroundHost(view)
            val style = if (use) runCatching {
                val blurMode = Reflect.findClass(blurModeOwner, loader)
                    .getDeclaredField("a").apply { isAccessible = true }.get(null)!!
                FluidCloudExpandedBuildScope.Style(Reflect.callMethod(blurMode, "getValue") == true)
            }.onFailure { report("Cannot select native expanded blur branch", it) }.getOrNull() else null
            // A nested, non-target initialization shadows the outer scope. Always restore
            // the scope in finally, including when the native builder throws.
            val result = scope.duringBuild(style) { chain.proceed() }
            if (view != null) {
                if (style == null) backgrounds.remove(view) else runCatching {
                    val background = view.background ?: return@runCatching
                    // Native no-blur drawables retain their shape, outline and smooth weight.
                    if (background is GradientDrawable) {
                        val owned = background.mutate() as GradientDrawable
                        owned.setColor(FluidCloudExpandedMaterialRules.NO_BLUR_COLOR)
                        view.background = owned
                    }
                    backgrounds[view] = WeakReference(view.background!!)
                    logged("expanded:background:${view.javaClass.name}",
                        "Expanded background remains native: ${view.background?.javaClass?.simpleName}; capsule excluded")
                }.onFailure { report("Cannot retain expanded native background", it) }
            }
            result
        })
        ModernHookRuntime.requireModule().deoptimize(builder)
        for ((className, methods) in FluidCloudExpandedMaterialRules.builderCallers(r8Layout)) runCatching {
            Reflect.findClass(className, loader).declaredMethods.filter { it.name in methods }
                .forEach { ModernHookRuntime.requireModule().deoptimize(it) }
        }.onFailure { report("Expanded native caller unavailable: $className", it) }
        logged("expanded:installed:$prefix", "Native expanded Pui material hooks installed; no resource overlay")
    }.onFailure { report("Expanded native material hook unavailable", it) }

    /** InstantContainer's template root can itself carry the native outer blur background. */
    fun retainBackground(view: View): Boolean {
        if (!enabled()) return false
        val native = backgrounds[view]?.get() ?: return false
        if (view.background !== native) view.background = native
        return true
    }

    private fun findBuilder(owner: Class<*>, root: Class<*>, overlay: Class<*>?): java.lang.reflect.Method? {
        val candidates = owner.declaredMethods.filter { method ->
            val types = method.parameterTypes
            method.returnType == Void.TYPE && types.size in 2..3 &&
                types[0] == View::class.java && types[1] == root &&
                (types.size == 2 || (overlay != null && types[2] == overlay))
        }
        // The overlay-aware form replaces the two-argument one when both exist.
        val preferred = candidates.filter { it.parameterCount == 3 }.ifEmpty { candidates }
        return (preferred.singleOrNull() ?: preferred.singleOrNull { it.name == "b" })
            ?.apply { isAccessible = true }
    }

    /** CardGradientOverlayView keeps its gradient drawable in one typed field (old f, 17.99 r8.cp). */
    private fun overlayGradientType(overlay: Class<*>): Class<*>? = overlay.declaredFields
        .map { it.type }
        .singleOrNull { Drawable::class.java.isAssignableFrom(it) && it != Drawable::class.java }

    private fun isBackgroundHost(view: View): Boolean {
        if (FluidCloudExpandedMaterialRules.isBackgroundHost(view.javaClass.name, false)) return true
        var parent = view.parent as? View
        while (parent != null) {
            if (parent.javaClass.name == "${FluidCloudMaterialRules.PLUGIN_PACKAGE}.seedling.card.ui.view.InstantContainer") {
                return runCatching { Reflect.getObjectField(parent, backgroundField) === view }.getOrDefault(false)
            }
            parent = parent.parent as? View
        }
        return false
    }
}
