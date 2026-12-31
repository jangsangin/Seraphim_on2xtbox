package dev.glass.soundbar

import android.content.Context
import android.util.Log
import android.view.KeyEvent
import com.mi.onextbox.lsp.SystemUiHookActivation
import com.mi.onextbox.lsp.compat.HotReloadLifecycle
import com.mi.onextbox.lsp.compat.ModernHookBridge
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** The ROM owns the dialog, materials, rows, gestures and audio policy. */
internal data class InstantContainerFields(
    val targetViewField: java.lang.reflect.Field,
    val vrmField: java.lang.reflect.Field,
)

internal object InstantContainerFieldScanner {
    private val cache =
        java.util.concurrent.ConcurrentHashMap<Class<*>, InstantContainerFields>()

    private fun collectInstanceFields(cls: Class<*>): List<java.lang.reflect.Field> {
        val result = mutableListOf<java.lang.reflect.Field>()
        var current: Class<*>? = cls
        while (current != null && current != Any::class.java) {
            for (f in current.declaredFields) {
                if (!java.lang.reflect.Modifier.isStatic(f.modifiers)) {
                    f.isAccessible = true
                    result.add(f)
                }
            }
            current = current.superclass
        }
        return result
    }

    fun resolve(container: Any): InstantContainerFields? {
        val cls = container.javaClass
        cache[cls]?.let { return it }
        val fields = collectInstanceFields(cls)

        val vrmField = fields.firstOrNull { f ->
            f.name == "q" && (
                f.type.name.contains("ViewRootManager") ||
                    runCatching { f.get(container)?.javaClass?.name?.contains("ViewRootManager") == true }.getOrDefault(false)
                )
        } ?: fields.firstOrNull { f ->
            f.type.name.contains("ViewRootManager")
        } ?: fields.firstOrNull { f ->
            runCatching { f.get(container)?.javaClass?.name?.contains("ViewRootManager") == true }.getOrDefault(false)
        } ?: return null

        val viewFields = fields.filter { android.view.View::class.java.isAssignableFrom(it.type) }
        val targetViewField = viewFields.firstOrNull { f ->
            f.name == "h" && (runCatching { f.get(container) != null }.getOrDefault(false) || viewFields.size == 1)
        } ?: viewFields.firstOrNull { f ->
            val v = runCatching { f.get(container) as? android.view.View }.getOrNull() ?: return@firstOrNull false
            val attached = runCatching { v.isAttachedToWindow }.getOrDefault(false)
            val sized = runCatching { v.width > 0 && v.height > 0 }.getOrDefault(false)
            attached || sized
        } ?: viewFields.filter { f ->
            runCatching { f.get(container) != null }.getOrDefault(false)
        }.singleOrNull()
            ?: viewFields.firstOrNull { it.name == "h" }
            ?: return null

        return InstantContainerFields(targetViewField, vrmField).also {
            cache[cls] = it
        }
    }
}

/**
 * Installs the glass engine in ONextBox's hook session. Upstream is a module of its own; here its
 * callbacks are entered from the shared dispatchers once the glass page's master switch is on.
 */
internal object SoundbarModule {
    private const val STATE = "colorglass"
    private val slots = ConcurrentHashMap<Executable, AtomicInteger>()

    private class HookTarget(private val executable: Executable) {
        fun intercept(hooker: XposedInterface.Hooker) {
            // Own ids per method keep the positional ids of the module's other adapters in place.
            val slot = slots.computeIfAbsent(executable) { AtomicInteger() }.getAndIncrement()
            ModernHookBridge.hookMethodFast(executable, "onextbox.$STATE.v1:$slot", hooker)
        }
    }

    private fun hook(executable: Executable) = HookTarget(executable)

    /**
     * SystemUI, the launcher and the game space. Nothing is hooked until the master switch is on, or in SystemUI
     * one of the light effects, which have their own switches on the Control Center page.
     */
    fun install(packageName: String, classLoader: ClassLoader) {
        val lights = packageName == "com.android.systemui"
        val keys = setOf(PanelSettings.MASTER_KEY) + if (lights) PanelSettings.LIGHT_KEYS else emptySet()
        SystemUiHookActivation.install("$STATE:$packageName", keys,
            enabled = { PanelSettings.read().let { it.enabled || lights && (it.lightsWanted || it.planeFlight) } }) {
            // Views, drawables and plugin hooks made by this engine stay in SystemUI and the launcher for
            // the life of the process. A new APK waits for a restart there, and this one keeps running.
            if (packageName != GameMultiAppVolume.packageName) {
                HotReloadLifecycle.register("$STATE:resources", canPrepare = { false })
            }
            onPackageReady(packageName, classLoader)
        }
    }

    /** One volume key hook that reads the settings on each key, so the framework can hot reload. */
    fun installSystemServer(classLoader: ClassLoader) = onSystemServerStarting(classLoader)

    private val hookedBaseDrawableClasses = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<Class<*>, Boolean>())
    )
    private val hookedPluginLoaders = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<ClassLoader, Boolean>())
    )
    private val hookedClockLoaders = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<ClassLoader, Boolean>())
    )

    private fun installClockPluginHooks(loader: ClassLoader?) {
        if (loader == null || !hookedClockLoaders.add(loader)) return
        runCatching {
            val clockTextClass = Class.forName(
                "com.oplus.keyguard.clock.digital.widget.MyCustomizedTextView",
                false,
                loader,
            )
            clockTextClass.declaredMethods.filter {
                it.name == "onDraw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
            }.forEach { method ->
                hook(method).intercept { chain ->
                    val view = chain.thisObject as? android.view.View
                    val canvas = chain.getArg(0) as? android.graphics.Canvas
                    val handled = if (view != null && canvas != null) {
                        runCatching {
                            NativeClockLiquidGlass.onDraw(view, canvas) { target ->
                                if (target === canvas) chain.proceed() else chain.proceed(arrayOf(target))
                            }
                        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Clock liquid glass draw failed", it) }
                            .getOrDefault(false)
                    } else false
                    if (!handled) chain.proceed()
                }
            }
            ModuleDebugLog.i("GlassSoundbar", "Lockscreen clock MyCustomizedTextView liquid glass hook installed")
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Lockscreen clock plugin hook unavailable", it) }
    }

    private var planeFlightHooked: Class<*>? = null

    /** The tile views may live in SystemUI itself or in its plugin, so this is tried with every loader. */
    private fun installPlaneFlight(loader: ClassLoader) {
        val base = runCatching {
            Class.forName("com.oplus.systemui.plugins.qs.customize.view.tile.OplusQSResizeableTileView", false, loader)
        }.getOrNull() ?: return hookLog(Log.INFO, "GlassSoundbar", "Plane flight: no tile class in ${loader.javaClass.simpleName}")
        if (planeFlightHooked === base) return
        planeFlightHooked = base
        runCatching {
            var hooks = 0
            val layouts = listOf("OneXOne", "TwoXOne", "TwoXTwo").mapNotNull { size ->
                runCatching { Class.forName(base.name + size, false, loader) }.getOrNull()
            }
            (layouts.asSequence() + generateSequence(base) { it.superclass }.takeWhile { it.name.startsWith("com.oplus") })
                .flatMap { it.declaredMethods.asSequence() }
                .filter { it.parameterCount == 1 && !java.lang.reflect.Modifier.isAbstract(it.modifiers) }
                .filter { it.name == "init" || it.name == "onStateChanged" || it.name == "setStateImmediately" }
                .forEach { method ->
                    hooks++
                    hook(method).intercept { chain ->
                        val before = (chain.thisObject as? android.view.View)?.let(GlassPlaneFlight::lastState)
                        val result = chain.proceed()
                        runCatching {
                            val view = chain.thisObject as android.view.View
                            if (method.name == "init") GlassPlaneFlight.onInit(view, chain.getArg(0))
                            else GlassPlaneFlight.onState(view, chain.getArg(0), method.name == "onStateChanged", before)
                        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Plane flight failed", it) }
                        result
                    }
                }
            val icons = runCatching {
                Class.forName("com.oplus.systemui.plugins.qs.customize.view.tile.OplusQSIconView", false, loader)
            }.getOrNull()
            generateSequence(icons) { it.superclass }.takeWhile { it.name.startsWith("com.oplus") || it.name.startsWith("com.android.systemui") }
                .flatMap { it.declaredMethods.asSequence() }
                .filter { it.name == "setIcon" && !java.lang.reflect.Modifier.isAbstract(it.modifiers) }
                .filter { it.parameterTypes.firstOrNull()?.name?.contains("State") == true }
                .forEach { method ->
                    hooks++
                    hook(method).intercept { chain ->
                        val holder = chain.thisObject as? android.view.View
                        val before = holder?.let(GlassPlaneFlight::lastState)
                        val result = chain.proceed()
                        runCatching {
                            if (holder != null) GlassPlaneFlight.onState(holder, chain.getArg(0), true, before)
                        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Plane flight failed", it) }
                        result
                    }
                }
            hookLog(Log.INFO, "GlassSoundbar", "Plane flight hooks installed: $hooks in ${base.name}, icon=${icons != null}")
        }.onFailure { hookLog(Log.WARN, "GlassSoundbar", "Plane flight hook unavailable", it) }
    }

    private fun installSystemUiPluginHooks(loader: ClassLoader?) {
        if (loader == null || !hookedPluginLoaders.add(loader)) return
        installBaseDrawableDrawHook(loader)
        installPlaneFlight(loader)
        val hookedDrawClasses = HashSet<Class<*>>()
        fun hookDrawableClassDraw(drawableClass: Class<*>, label: String) {
            if (!android.graphics.drawable.Drawable::class.java.isAssignableFrom(drawableClass)) return
            if (drawableClass.name.startsWith("android.")) return
            if (!hookedDrawClasses.add(drawableClass)) return
            drawableClass.declaredMethods.filter {
                it.name == "draw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
            }.forEach { method ->
                hook(method).intercept { chain ->
                    if (NativeSystemUiGlass.shouldHideFluidCloudStroke(null)) null else chain.proceed()
                }
            }
            ModuleDebugLog.i("GlassSoundbar", "SystemUIPlugin $label draw hide hook installed: ${drawableClass.name}")
        }
        runCatching {
            val pageBgClass = Class.forName(
                "com.oplus.systemui.plugins.shared.template.page.view.PageBackgroundView",
                false,
                loader,
            )
            pageBgClass.declaredFields.forEach { field ->
                hookDrawableClassDraw(field.type, "PageLightDrawable")
            }
            pageBgClass.declaredMethods.filter {
                it.name == "setMultiLightParams" && it.parameterCount == 1
            }.forEach { method ->
                hook(method).intercept { chain ->
                    val view = chain.thisObject as? android.view.View
                    if (NativeSystemUiGlass.shouldHideFluidCloudStroke(view?.context)) {
                        chain.proceed(arrayOf(emptyList<Any>()))
                    } else {
                        chain.proceed()
                    }
                }
            }
            ModuleDebugLog.i("GlassSoundbar", "SystemUIPlugin PageBackgroundView MultiLight hide hook installed")
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "SystemUIPlugin PageBackgroundView hook unavailable", it) }
        runCatching {
            val mediaBgClass = Class.forName(
                "com.oplus.systemui.plugins.shared.template.component.media.view.MediaBackGroundView",
                false,
                loader,
            )
            mediaBgClass.declaredFields.forEach { field ->
                hookDrawableClassDraw(field.type, "PluginMultiLightDrawable")
            }
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "SystemUIPlugin MediaBackGroundView hook unavailable", it) }
        runCatching {
            val cardOverlayClass = Class.forName(
                "com.oplus.systemui.plugins.seedling.card.ui.view.CardGradientOverlayView",
                false,
                loader,
            )
            cardOverlayClass.declaredFields.forEach { field ->
                hookDrawableClassDraw(field.type, "CardGradientOverlayDrawable")
            }
            cardOverlayClass.declaredMethods.filter {
                it.name == "a" && it.parameterCount == 2
            }.forEach { method ->
                hook(method).intercept { chain ->
                    val view = chain.thisObject as? android.view.View
                    if (NativeSystemUiGlass.shouldHideFluidCloudStroke(view?.context)) {
                        view?.visibility = android.view.View.GONE
                        null
                    } else {
                        chain.proceed()
                    }
                }
            }
            ModuleDebugLog.i("GlassSoundbar", "SystemUIPlugin CardGradientOverlayView stroke hide hook installed")
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "SystemUIPlugin CardGradientOverlayView hook unavailable", it) }
        runCatching {
            val cardBgClass = Class.forName(
                "com.oplus.systemui.plugins.seedling.card.ui.view.CardBackgroundView",
                false,
                loader,
            )
            cardBgClass.declaredMethods.filter {
                (it.name == "onAttachedToWindow" && it.parameterCount == 0) ||
                    (it.name == "onConfigurationChanged" && it.parameterCount == 1)
            }.forEach { method ->
                hook(method).intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? android.view.View)?.let { cardBgView ->
                        runCatching {
                            if (!NativeSystemUiGlass.attachFluidCardBlur(cardBgView)) {
                                // During onAttachedToWindow() ViewRootImpl's SurfaceControl is not
                                // valid yet; retry after relayoutWindow() completes.
                                cardBgView.post {
                                    runCatching { NativeSystemUiGlass.syncFluidCardBlur(cardBgView) }
                                }
                            }
                        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "CardBackgroundView attach hook failed", it) }
                    }
                    result
                }
            }
            cardBgClass.declaredMethods.filter {
                it.name == "draw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
            }.forEach { method ->
                hook(method).intercept { chain ->
                    (chain.thisObject as? android.view.View)?.let { cardBgView ->
                        runCatching { NativeSystemUiGlass.syncFluidCardBlur(cardBgView) }
                            .onFailure { ModuleDebugLog.w("GlassSoundbar", "CardBackgroundView draw sync failed", it) }
                    }
                    chain.proceed()
                }
            }
            cardBgClass.declaredMethods.filter {
                it.name == "onDetachedFromWindow" && it.parameterCount == 0
            }.forEach { method ->
                hook(method).intercept { chain ->
                    (chain.thisObject as? android.view.View)?.let { cardBgView ->
                        runCatching { NativeSystemUiGlass.detachFluidCardBlur(cardBgView) }
                    }
                    chain.proceed()
                }
            }
            cardBgClass.declaredMethods.filter {
                it.name == "setBlurRadiusFollowAlpha" && it.parameterCount == 1 &&
                    it.parameterTypes[0] == Float::class.javaPrimitiveType
            }.forEach { method ->
                hook(method).intercept { chain ->
                    val cardBgView = chain.thisObject as? android.view.View
                    if (cardBgView != null && NativeSystemUiGlass.isFluidCardBlurActive(cardBgView)) {
                        val f = (chain.getArg(0) as Float).coerceIn(0f, 1f)
                        cardBgView.background?.alpha = (255f * f).toInt().coerceIn(0, 255)
                        null
                    } else {
                        chain.proceed()
                    }
                }
            }
            ModuleDebugLog.i("GlassSoundbar", "SystemUIPlugin CardBackgroundView fluid cloud liquid glass hook installed")
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "SystemUIPlugin CardBackgroundView hook unavailable", it) }
        runCatching {
            val bgUtilsClass = Class.forName(
                "com.oplus.systemui.plugins.r8.t41",
                false,
                loader,
            )
            val candidates = bgUtilsClass.declaredMethods.filter {
                it.name == "l" && it.parameterCount == 3 &&
                    android.view.View::class.java.isAssignableFrom(it.parameterTypes[0])
            }.ifEmpty {
                bgUtilsClass.declaredMethods.filter {
                    it.parameterCount == 3 &&
                        android.view.View::class.java.isAssignableFrom(it.parameterTypes[0]) &&
                        it.parameterTypes[1].name.contains("ViewRootManager") &&
                        android.view.View::class.java.isAssignableFrom(it.parameterTypes[2])
                }
            }
            candidates.forEach { method ->
                hook(method).intercept { chain ->
                    val result = chain.proceed()
                    val targetView = chain.getArg(0) as? android.view.View
                    val vrm = chain.getArg(1)
                    val overlay = chain.getArg(2) as? android.view.View
                    if (targetView != null) {
                        runCatching {
                            if (!NativeSystemUiGlass.attachFluidCardBlur(targetView, vrm, overlay)) {
                                targetView.post {
                                    runCatching { NativeSystemUiGlass.syncFluidCardBlur(targetView, vrm, overlay) }
                                }
                            }
                        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Fluid Cloud BackgroundUtils.l attach failed", it) }
                    }
                    result
                }
            }
            ModuleDebugLog.i("GlassSoundbar", "SystemUIPlugin BackgroundUtils fluid cloud liquid glass hook installed")
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "SystemUIPlugin BackgroundUtils hook unavailable", it) }
        runCatching {
            val instantContainerClass = Class.forName(
                "com.oplus.systemui.plugins.seedling.card.ui.view.InstantContainer",
                false,
                loader,
            )
            instantContainerClass.declaredMethods.filter {
                it.name == "dispatchDraw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
            }.forEach { method ->
                hook(method).intercept { chain ->
                    val container = chain.thisObject
                    if (container != null) {
                        val fields = InstantContainerFieldScanner.resolve(container)
                        val targetView = fields?.targetViewField?.let { runCatching { it.get(container) as? android.view.View }.getOrNull() }
                        val vrm = fields?.vrmField?.let { runCatching { it.get(container) }.getOrNull() }
                        if (targetView != null && targetView.isAttachedToWindow && vrm != null) {
                            runCatching { NativeSystemUiGlass.syncFluidCardBlur(targetView, vrm, null) }
                                .onFailure { ModuleDebugLog.w("GlassSoundbar", "InstantContainer draw sync failed", it) }
                        }
                    }
                    chain.proceed()
                }
            }
            instantContainerClass.declaredMethods.filter {
                it.name == "onDetachedFromWindow" && it.parameterCount == 0
            }.forEach { method ->
                hook(method).intercept { chain ->
                    val container = chain.thisObject
                    if (container != null) {
                        val targetView = InstantContainerFieldScanner.resolve(container)?.targetViewField
                            ?.let { runCatching { it.get(container) as? android.view.View }.getOrNull() }
                            ?: (Reflect.fieldOrNull(container, "h") as? android.view.View)
                        targetView?.let {
                            runCatching { NativeSystemUiGlass.detachFluidCardBlur(it) }
                        }
                    }
                    chain.proceed()
                }
            }
            ModuleDebugLog.i("GlassSoundbar", "SystemUIPlugin InstantContainer fluid cloud liquid glass hook installed")
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "SystemUIPlugin InstantContainer hook unavailable", it) }
    }

    private fun installBaseDrawableDrawHook(loader: ClassLoader?) {
        if (loader == null) return
        runCatching {
            val baseDrawableClass = Class.forName(
                "com.oplus.posteffect.drawable.BaseDrawable",
                false,
                loader,
            )
            if (!hookedBaseDrawableClasses.add(baseDrawableClass)) return
            baseDrawableClass.declaredMethods.filter {
                it.name == "draw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
            }.forEach { method ->
                hook(method).intercept { chain ->
                    val drawable = chain.thisObject as? android.graphics.drawable.Drawable
                    val canvas = chain.getArg(0) as? android.graphics.Canvas
                    val handled = if (drawable != null && canvas != null) {
                        runCatching {
                            NativeSystemUiGlass.drawDirectBlur(drawable, canvas) { target ->
                                if (target === canvas) chain.proceed() else chain.proceed(arrayOf(target))
                            }
                        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Direct blur liquid glass draw failed", it) }
                            .getOrDefault(false)
                    } else false
                    if (!handled) chain.proceed()
                }
            }
            ModuleDebugLog.i("GlassSoundbar", "BaseDrawable direct blur hook installed for loader=$loader")
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "BaseDrawable direct blur hook unavailable for loader=$loader", it) }
    }

    private fun hookLog(priority: Int, tag: String, message: String, error: Throwable? = null) {
        ModuleDebugLog.write(priority, tag, message, error)
    }
    private fun blocksAppVolume(): Boolean = PanelSettings.read().let { it.enabled && it.blockAppVolume }

    private fun onSystemServerStarting(classLoader: ClassLoader) {
        runCatching {
            val policy = Class.forName("com.android.server.policy.PhoneWindowManager", false, classLoader)
            val dispatch = policy.getDeclaredMethod("dispatchDirectAudioEvent", KeyEvent::class.java).apply {
                isAccessible = true
            }
            val intercept = policy.declaredMethods.single {
                it.name == "interceptKeyBeforeDispatching" && KeyEvent::class.java in it.parameterTypes &&
                    (it.returnType == Boolean::class.javaPrimitiveType || it.returnType == Long::class.javaPrimitiveType)
            }
            val eventIndex = intercept.parameterTypes.indexOf(KeyEvent::class.java)
            val booleanResult = intercept.returnType == Boolean::class.javaPrimitiveType
            var loggingInitialized = false
            hook(intercept).intercept { chain ->
                // Native policy handles combinations, delays and consumed keys first.
                val result = chain.proceed()
                val event = chain.getArg(eventIndex) as KeyEvent
                if (event.keyCode != KeyEvent.KEYCODE_VOLUME_UP && event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN &&
                    event.keyCode != KeyEvent.KEYCODE_VOLUME_MUTE) return@intercept result
                runCatching {
                    if (!loggingInitialized) {
                        ModuleDebugLog.initialize(Reflect.field(chain.thisObject!!, "mContext") as Context)
                        loggingInitialized = true
                        ModuleDebugLog.i("GlassSoundbar", "Volume key policy installed: $intercept; enabled=${blocksAppVolume()}")
                    }
                    val passesToApp = if (booleanResult) result == false else result == 0L
                    if (!blocksAppVolume() || !passesToApp) return@runCatching result
                    dispatch.invoke(chain.thisObject, event)
                    if (booleanResult) true else -1L
                }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Native volume key dispatch failed", it) }
                    .getOrDefault(result)
            }
            hookLog(Log.INFO, "GlassSoundbar", "System framework volume key hook installed: $intercept")
        }.onFailure { hookLog(Log.ERROR, "GlassSoundbar", "System framework volume key hook unavailable", it) }
    }

    private fun onPackageReady(packageName: String, classLoader: ClassLoader) {
        if (packageName == GameMultiAppVolume.packageName) {
            runCatching {
                val show = Class.forName(GameMultiAppVolume.automaticShow, false, classLoader)
                check(show.getDeclaredField("label").type == Int::class.javaPrimitiveType)
                hook(show.getDeclaredMethod("invokeSuspend", Any::class.java)).intercept { chain ->
                    val seed: Any? = chain.getArg(0)
                    val suppress = runCatching { GameMultiAppVolume.shouldSuppress(chain.thisObject!!, seed) }
                        .onFailure { ModuleDebugLog.e("GlassSoundbar", "Game app-volume overlay check failed", it) }
                        .getOrDefault(false)
                    if (suppress) {
                        ModuleDebugLog.i("GlassSoundbar", "Game automatic app-volume overlay suppressed")
                        seed
                    } else chain.proceed()
                }
                hookLog(Log.INFO, "GlassSoundbar", "Game automatic app-volume overlay hook installed")
            }.onFailure { hookLog(Log.ERROR, "GlassSoundbar", "Game app-volume overlay hook unavailable", it) }
            runCatching {
                val feature = Class.forName(GameMultiAppVolume.newVolumeUiFeature, false, classLoader)
                var hooked = 0
                feature.declaredMethods.forEach { method ->
                    when {
                        method.name in GameMultiAppVolume.disabledBooleanMethods &&
                            method.returnType == Boolean::class.javaPrimitiveType -> {
                            hook(method).intercept { chain ->
                                val disable = runCatching { GameMultiAppVolume.shouldDisableNewVolumeBar() }
                                    .onFailure { ModuleDebugLog.e("GlassSoundbar", "Game volume bar gate check failed", it) }
                                    .getOrDefault(false)
                                if (disable) false else chain.proceed()
                            }
                            hooked++
                        }
                        method.name in GameMultiAppVolume.suppressedVoidMethods &&
                            method.returnType == Void.TYPE -> {
                            hook(method).intercept { chain ->
                                val disable = runCatching { GameMultiAppVolume.shouldDisableNewVolumeBar() }
                                    .onFailure { ModuleDebugLog.e("GlassSoundbar", "Game volume bar intercept check failed", it) }
                                    .getOrDefault(false)
                                if (disable) null else chain.proceed()
                            }
                            hooked++
                        }
                    }
                }
                hookLog(Log.INFO, "GlassSoundbar", "Game new volume bar handover hooks installed: count=$hooked")
            }.onFailure { hookLog(Log.INFO, "GlassSoundbar", "Game new volume bar feature not present: ${it.message}") }
            runCatching {
                val legacy = Class.forName(GameMultiAppVolume.legacyFeature, false, classLoader)
                hook(legacy.getDeclaredMethod("onSystemVolumeChanged")).intercept { chain ->
                    val suppress = runCatching { GameMultiAppVolume.shouldHideAutomaticMultiVolume() }
                        .onFailure { ModuleDebugLog.e("GlassSoundbar", "Legacy game multi-volume check failed", it) }
                        .getOrDefault(false)
                    if (suppress) {
                        ModuleDebugLog.i("GlassSoundbar", "Legacy game automatic multi-volume trigger suppressed")
                        null
                    } else chain.proceed()
                }
                hookLog(Log.INFO, "GlassSoundbar", "Legacy game automatic multi-volume hook installed")
            }.onFailure { hookLog(Log.INFO, "GlassSoundbar", "Legacy game multi-volume feature not present: ${it.message}") }
            return
        }
        if (packageName == "com.android.launcher") {
            Thread({ runCatching { NativeLiquidGlass.prewarmShaders() } }, "SoundbarShaderWarmup").apply {
                isDaemon = true
                start()
            }
            runCatching {
                hook(LauncherBackdropBlur.method()).intercept { chain ->
                    runCatching { chain.getArg(0)?.let(LauncherBackdropBlur::onParam) }
                        .onFailure { ModuleDebugLog.w("GlassSoundbar", "Launcher backdrop blur kept as it is", it) }
                    chain.proceed()
                }
            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Launcher backdrop blur hook unavailable", it) }
            runCatching {
                val scrim = Class.forName("com.android.launcher3.graphics.Scrim", false, classLoader)
                hook(scrim.getDeclaredMethod("draw", android.graphics.Canvas::class.java)).intercept { chain ->
                    val handled = runCatching {
                        RecentsBackdrop.drawScrim(chain.thisObject!!, chain.getArg(0) as android.graphics.Canvas)
                    }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Overview scrim failed", it) }.getOrDefault(false)
                    if (handled) null else chain.proceed()
                }
            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Overview scrim unavailable", it) }
            val dynamicRadiusHook = runCatching {
                val manager = Class.forName("com.oplus.graphics.OplusBlurManager", false, classLoader)
                val blurParam = Class.forName("com.oplus.graphics.OplusBlurParam", false, classLoader)
                val setter = manager.getDeclaredMethod(
                    "setBackgroundBlurRadius", android.view.SurfaceControl.Transaction::class.java,
                    android.view.SurfaceControl::class.java, Int::class.javaPrimitiveType, blurParam,
                )
                hook(setter).intercept { chain ->
                    val stock = chain.getArg(2) as Int
                    val radius = RecentsBackdrop.transactionRadius(stock)
                    if (radius == stock) chain.proceed()
                    else chain.proceed(arrayOf(chain.getArg(0), chain.getArg(1), radius, chain.getArg(3)))
                }
                true
            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Overview transaction hook unavailable", it) }
                .getOrDefault(false)
            runCatching {
                val depth = Class.forName(
                    "com.android.launcher3.uioverrides.states.OplusDepthController", false, classLoader,
                )
                hook(depth.getDeclaredMethod("setBlur", Float::class.javaPrimitiveType, Boolean::class.javaPrimitiveType))
                    .intercept { chain ->
                        val controller = chain.thisObject!!
                        val factor = runCatching { RecentsBackdrop.depthFactor(controller) }.getOrDefault(1f)
                        val staticBlur = runCatching {
                            Reflect.fieldOrNull(controller, "mStaticBlurView") is android.view.View &&
                                Reflect.fieldOrNull(controller, "mCurrentBlur") == -1
                        }.getOrDefault(false)
                        if (factor != 1f && (staticBlur || !dynamicRadiusHook)) {
                            val progress = chain.getArg(0) as Float
                            val result = chain.proceed(arrayOf((progress * factor).coerceIn(0f, 1f), chain.getArg(1)))
                            runCatching { Reflect.set(controller, "mBlur", progress) }
                            result
                        } else {
                            RecentsBackdrop.withDepth(factor) { chain.proceed() }
                        }
                    }
            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Overview depth hook unavailable", it) }
            runCatching {
                val layerBlurClass = Class.forName(
                    "com.android.launcher3.uioverrides.states.blurdrawable.LayerBlurDrawable",
                    false,
                    classLoader,
                )
                layerBlurClass.declaredMethods.filter {
                    it.name == "draw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
                }.forEach { method ->
                    hook(method).intercept { chain ->
                        val drawable = chain.thisObject as? android.graphics.drawable.Drawable
                        val canvas = chain.getArg(0) as? android.graphics.Canvas
                        val handled = if (drawable != null && canvas != null) {
                            runCatching {
                                NativeLauncherGlass.drawLayerBlur(drawable, canvas)
                            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Launcher LayerBlurDrawable draw failed", it) }
                                .getOrDefault(false)
                        } else false
                        if (!handled) chain.proceed()
                    }
                }
                hookLog(Log.INFO, "GlassSoundbar", "Launcher LayerBlurDrawable liquid glass hook installed")
            }.onFailure { hookLog(Log.INFO, "GlassSoundbar", "Launcher LayerBlurDrawable hook unavailable: ${it.message}") }
            runCatching {
                val renderEffectClass = Class.forName(
                    "com.android.launcher3.uioverrides.states.blurdrawable.RenderEffectDrawable",
                    false,
                    classLoader,
                )
                renderEffectClass.declaredMethods.filter {
                    it.name == "draw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
                }.forEach { method ->
                    hook(method).intercept { chain ->
                        val drawable = chain.thisObject as? android.graphics.drawable.Drawable
                        val canvas = chain.getArg(0) as? android.graphics.Canvas
                        val handled = if (drawable != null && canvas != null) {
                            runCatching {
                                NativeLauncherGlass.drawRenderEffectBlur(drawable, canvas) { target ->
                                    if (target === canvas) chain.proceed() else chain.proceed(arrayOf(target))
                                }
                            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Launcher RenderEffectDrawable draw failed", it) }
                                .getOrDefault(false)
                        } else false
                        if (!handled) chain.proceed()
                    }
                }
                renderEffectClass.declaredMethods.filter {
                    it.name == "setBackdropRenderEffect" && it.parameterCount == 2 &&
                        it.parameterTypes[0] == android.graphics.RenderEffect::class.java &&
                        it.parameterTypes[1] == Int::class.javaPrimitiveType
                }.forEach { method ->
                    hook(method).intercept { chain ->
                        val drawable = chain.thisObject as? android.graphics.drawable.Drawable
                        val incoming = chain.getArg(0) as? android.graphics.RenderEffect
                        val replacement = if (drawable != null && incoming != null) {
                            runCatching { NativeLauncherGlass.interceptBackdropRenderEffect(drawable, incoming) }
                                .onFailure { ModuleDebugLog.w("GlassSoundbar", "Launcher setBackdropRenderEffect intercept failed", it) }
                                .getOrDefault(incoming)
                        } else incoming
                        if (replacement !== incoming) {
                            chain.proceed(arrayOf(replacement, chain.getArg(1)))
                        } else {
                            chain.proceed()
                        }
                    }
                }
                hookLog(Log.INFO, "GlassSoundbar", "Launcher RenderEffectDrawable liquid glass hook installed")
            }.onFailure { hookLog(Log.INFO, "GlassSoundbar", "Launcher RenderEffectDrawable hook unavailable: ${it.message}") }
            runCatching {
                val blurUtilsClass = Class.forName(
                    "com.android.launcher3.allapps.search.AllAppsBlurUtils",
                    false,
                    classLoader,
                )
                blurUtilsClass.declaredMethods.filter {
                    it.name == "setBlurProgress" && it.parameterCount == 2 &&
                        it.parameterTypes[0] == android.view.View::class.java &&
                        it.parameterTypes[1] == Float::class.javaPrimitiveType
                }.forEach { method ->
                    hook(method).intercept { chain ->
                        val targetView = chain.getArg(0) as? android.view.View
                        val progress = chain.getArg(1) as? Float ?: 0f
                        val handled = if (targetView != null) {
                            runCatching { NativeLauncherGlass.onAllAppsBlurProgress(targetView, progress) }
                                .onFailure { ModuleDebugLog.w("GlassSoundbar", "AllAppsBlurUtils liquid glass failed", it) }
                                .getOrDefault(false)
                        } else false
                        if (!handled) chain.proceed() else null
                    }
                }
                hookLog(Log.INFO, "GlassSoundbar", "Launcher AllAppsBlurUtils liquid glass hook installed")
            }.onFailure { hookLog(Log.INFO, "GlassSoundbar", "Launcher AllAppsBlurUtils hook unavailable: ${it.message}") }
            runCatching {
                val categoryTabClass = Class.forName(
                    "com.android.launcher3.allapps.OplusAllAppCategoryTabView",
                    false,
                    classLoader,
                )
                val transparentPaintArray = arrayOf(android.graphics.Paint().apply { color = android.graphics.Color.TRANSPARENT })
                categoryTabClass.declaredMethods.filter {
                    it.name == "getCustomBackgroundPaint" && it.parameterCount == 0
                }.forEach { method ->
                    hook(method).intercept { chain ->
                        val tabView = chain.thisObject as? android.view.View
                        if (NativeLauncherGlass.isLauncherGlassEnabled(tabView?.context)) {
                            transparentPaintArray
                        } else {
                            chain.proceed()
                        }
                    }
                }
                val segmentLayoutClass = Class.forName(
                    "com.coui.appcompat.segmentbutton.COUISegmentButtonLayout",
                    false,
                    classLoader,
                )
                segmentLayoutClass.declaredMethods.filter {
                    it.name == "onDraw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
                }.forEach { method ->
                    hook(method).intercept { chain ->
                        val tabView = chain.thisObject as? android.view.View
                        if (tabView != null && categoryTabClass.isInstance(tabView)) {
                            runCatching { NativeLauncherGlass.syncCategoryTabGlass(tabView) }
                                .onFailure { ModuleDebugLog.w("GlassSoundbar", "CategoryTab liquid glass sync failed", it) }
                        }
                        chain.proceed()
                    }
                }
                segmentLayoutClass.declaredMethods.filter {
                    (it.name == "onAttachedToWindow" && it.parameterCount == 0) ||
                        ((it.name == "setMaterialEffectEnabled" || it.name == "setIsDrawMaterialEffect") &&
                            it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType)))
                }.forEach { method ->
                    hook(method).intercept { chain ->
                        val result = chain.proceed()
                        val tabView = chain.thisObject as? android.view.View
                        if (tabView != null && categoryTabClass.isInstance(tabView)) {
                            runCatching { NativeLauncherGlass.syncCategoryTabGlass(tabView, force = true) }
                                .onFailure { ModuleDebugLog.w("GlassSoundbar", "CategoryTab liquid glass rebind failed", it) }
                        }
                        result
                    }
                }
                hookLog(Log.INFO, "GlassSoundbar", "Launcher OplusAllAppCategoryTabView liquid glass hook installed")
            }.onFailure { hookLog(Log.INFO, "GlassSoundbar", "Launcher OplusAllAppCategoryTabView hook unavailable: ${it.message}") }
            return
        }
        if (packageName != "com.android.systemui") return
        val profile = DeviceProfile.detect(classLoader)
        runCatching {
            val activityThread = Class.forName("android.app.ActivityThread")
            val systemUiContext = activityThread.getDeclaredMethod("currentApplication").invoke(null) as? Context
            systemUiContext?.let(ModuleDebugLog::initialize)
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Debug log startup deferred", it) }
        hookLog(Log.INFO, "GlassSoundbar", DeviceProfile.detectionSummary)
        if (profile == null) {
            ModuleDebugLog.w("GlassSoundbar", "Neither volume contract matched; keeping stock panel. ${DeviceProfile.detectionSummary}")
            return
        }
        runCatching {
            val dispatch = android.view.ViewGroup::class.java
                .getDeclaredMethod("dispatchTouchEvent", android.view.MotionEvent::class.java)
            hook(dispatch).intercept { chain ->
                runCatching {
                    GlassTouchEffects.onDispatch(
                        chain.thisObject as android.view.ViewGroup, chain.getArg(0) as android.view.MotionEvent,
                    )
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Glass touch effect failed", it) }
                runCatching {
                    GlassLightField.onDispatch(
                        chain.thisObject as android.view.ViewGroup, chain.getArg(0) as android.view.MotionEvent,
                    )
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Light spread failed", it) }
                chain.proceed()
            }
            hookLog(Log.INFO, "GlassSoundbar", "Glass touch effect hook installed")
        }.onFailure { hookLog(Log.WARN, "GlassSoundbar", "Glass touch effect hook unavailable", it) }
        installPlaneFlight(classLoader)
        GlassPlaneFlight.logger = { hookLog(Log.INFO, "GlassSoundbar", it) }
        GlassLightField.logger = { hookLog(Log.INFO, "GlassSoundbar", it) }
        Thread({ MochiGlassEngine.prewarm() }, "MochiGlassWarmup").apply {
            isDaemon = true
            start()
        }
        // Optional multi-app UI hooks must not affect audio data or prevent the main hooks.
        runCatching {
            val dialog = Class.forName("com.oplus.systemui.volume.OplusVolumeDialogImpl", false, classLoader)
            val row = Class.forName("com.oplus.systemui.volume.view.OplusVolumeRow", false, classLoader)
            check(row.getDeclaredField("isMultiMediaVolume").type == Boolean::class.javaPrimitiveType)
            val visible = dialog.getDeclaredMethod("shouldBeVisibleH", row, row, Boolean::class.javaPrimitiveType)
            check(visible.returnType == Boolean::class.javaPrimitiveType)
            hook(visible).intercept { chain ->
                val result = chain.proceed()
                val hide = runCatching {
                    NativeMultiAppVolume.shouldHideRow(chain.thisObject!!, chain.getArg(0), chain.getArg(2) as Boolean)
                }.onFailure { ModuleDebugLog.e("GlassSoundbar", "App-volume slider visibility failed; keeping native result", it) }
                    .getOrDefault(false)
                if (hide) false else if (result == true) result else {
                    val keepAlarm = runCatching {
                        NativePanelRows.shouldKeepAlarm(chain.thisObject!!, chain.getArg(0), chain.getArg(2) as Boolean)
                    }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Call alarm visibility check failed; keeping native result", it) }
                        .getOrDefault(false)
                    if (keepAlarm) true else result
                }
            }
            ModuleDebugLog.i("GlassSoundbar", "App-volume visibility and call alarm retention hooks installed")
        }.onFailure { ModuleDebugLog.e("GlassSoundbar", "App-volume slider visibility hook unavailable; keeping stock rows", it) }
        runCatching {
            val adapter = Class.forName("com.oplus.systemui.volume.VolumeListAdapter", false, classLoader)
            val filter = adapter.getDeclaredMethod("filterSideList")
            check(filter.returnType == Boolean::class.javaPrimitiveType)
            check(List::class.java.isAssignableFrom(adapter.getDeclaredField("sideShowList").type))
            hook(filter).intercept { chain ->
                val result = chain.proceed()
                val removed = runCatching { NativeMultiAppVolume.filterSideRows(chain.thisObject!!) }
                    .onFailure { ModuleDebugLog.e("GlassSoundbar", "App-volume side-list filter failed; keeping native rows", it) }
                    .getOrDefault(false)
                if (removed) true else result
            }
            ModuleDebugLog.i("GlassSoundbar", "Automatic app-volume slider side-list hook installed")
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "App-volume side-list hook unavailable", it) }
        runCatching {
            val adapter = Class.forName("com.oplus.systemui.volume.VolumeListAdapter", false, classLoader)
            val select = adapter.getDeclaredMethod("switchToDataSourcePanel", Boolean::class.javaPrimitiveType)
            check(adapter.getDeclaredField("panelShowList").type == java.util.ArrayList::class.java)
            val coldSelect = adapter.declaredMethods.filter { it.name == "switchToColdPanelExpand" && it.parameterCount == 1 }
            (listOf(select) + coldSelect).forEach { method ->
                hook(method).intercept { chain ->
                    val owner = chain.thisObject!!
                    val selection = runCatching { NativePanelRows.prepare(owner) }
                        .onFailure { ModuleDebugLog.e("GlassSoundbar", "Call panel row selection unavailable; keeping native list", it) }
                        .getOrNull()
                    try {
                        chain.proceed()
                    } finally {
                        if (selection != null) runCatching { NativePanelRows.finish(owner, selection) }
                            .onFailure { ModuleDebugLog.e("GlassSoundbar", "Call panel display cache restore failed", it) }
                    }
                }
            }
            ModuleDebugLog.i("GlassSoundbar", "Call panel alarm retention hook installed")
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Call panel alarm retention unavailable", it) }
        // Optional color hooks must never prevent installation of the main panel hooks.
        runCatching {
            var iconType: Class<*>? = Class.forName("com.oplus.anim.EffectiveAnimationView", false, classLoader)
            var draw: java.lang.reflect.Method? = null
            while (iconType != null && draw == null) {
                draw = iconType.declaredMethods.firstOrNull {
                    it.name == "onDraw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
                }
                iconType = iconType.superclass
            }
            hook(checkNotNull(draw) { "Animated icon draw entry missing" }).intercept { chain ->
                NativeVolumeIconColors.draw(chain.thisObject as android.view.View,
                    chain.getArg(0) as android.graphics.Canvas) { chain.proceed() }
            }
            val ability = Class.forName("com.oplus.systemui.volume.ability.IconAbility", false, classLoader)
            val updates = ability.declaredMethods.filter { it.name == "updateVolumeRowH" && it.parameterCount == 3 }
            check(updates.isNotEmpty()) { "Volume icon update entry missing" }
            updates.forEach { method ->
                hook(method).intercept { chain ->
                    val result = chain.proceed()
                    runCatching { NativeVolumeIconColors.update(chain.getArg(0)) }
                        .onFailure { ModuleDebugLog.e("GlassSoundbar", "Volume icon color update failed", it) }
                    result
                }
            }
            ModuleDebugLog.i("GlassSoundbar", "Volume icon color hooks installed")
        }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Volume icon colors unavailable; keeping native colors", it) }
        try {
            val feature = Class.forName("com.oplusos.systemui.common.feature.FeatureOption", false, classLoader)
            val sideMethod = feature.getDeclaredMethod("isOplusVolumeKeyInRight")
            val stockRight = sideMethod.invoke(null) as Boolean
            var onRight = stockRight
            val layoutSides = java.util.WeakHashMap<Any, Boolean>()
            hook(sideMethod).intercept { onRight }
            val type = Class.forName("com.oplus.systemui.volume.OplusVolumeDialogImpl", false, classLoader)
            val dialogHooks = type.declaredMethods.filter {
                it.name == "showH" || it.name == "expandPanel" || it.name == "expandPanelFromExternal"
            }
            check(dialogHooks.any { it.name == "showH" } && dialogHooks.any { it.name == "expandPanel" }) {
                "Required native volume dialog hooks were not found"
            }
            dialogHooks.forEach { method ->
                hook(method).intercept { chain ->
                    val isExpand = method.name == "expandPanel" || method.name == "expandPanelFromExternal"
                    val directExternalExpand = method.name == "showH" && method.parameterCount >= 3 && chain.getArg(2) != null
                    var native: Any? = null
                    var showSettings: PanelSettings? = null
                    runCatching {
                        val target = chain.thisObject!!
                        val context = Reflect.field(target, "mContext") as Context
                        ModuleDebugLog.initialize(context)
                        native = Reflect.field(target, "mOplusVolumeDialogView")!!
                        if (method.name == "showH") {
                            val settings = PanelSettings.read(context).also { showSettings = it }
                            onRight = if (settings.enabled) !settings.leftSide else stockRight
                            if (layoutSides[native] != onRight) {
                                if (NativePanelLayout.activeNative === native) NativePanelLayout.restore(native)
                                Reflect.set(target, "mConfigChanged", true)
                            }
                            NativeActions.setWindowTouchThrough(native, false)
                        }
                        if (isExpand && Reflect.call(native, "isDismissing") != true &&
                            (method.name != "expandPanelFromExternal" || Reflect.field(target, "mExpanded") != true)) {
                            if (method.name == "expandPanelFromExternal") {
                                runCatching {
                                    val externalSystem = Reflect.field(target, "mExternalExpandSystemPanel") as? Boolean
                                    val adapter = Reflect.field(native, "volumeListAdapter")
                                    if (externalSystem != null && adapter != null) {
                                        Reflect.call(adapter, "setPanelType", externalSystem)
                                    }
                                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "External panel type sync failed", it) }
                                if (NativePanelLayout.activeNative === native) NativePanelLayout.restore(native)
                            }
                            val settings = PanelSettings.read(Reflect.field(target, "mContext") as Context)
                            if (method.name == "expandPanelFromExternal") NativePanelLayout.applyOrDefer(native, settings)
                            else NativePanelLayout.apply(native, settings)
                        } else if (method.name == "showH" && Reflect.field(target, "mExpanded") != true &&
                            NativePanelLayout.activeNative === native) {
                            NativePanelLayout.restore(native)
                        }
                        if (method.name == "showH" && !directExternalExpand && Reflect.field(target, "mExpanded") != true) {
                            NativeVolumeLength.apply(native, showSettings ?: PanelSettings.read(context))
                        }
                    }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Stock dialog retained", it) }
                    val result = chain.proceed()
                    if (isExpand) runCatching {
                        native?.let { NativePanelLayout.hideTitle(it) }
                        ModuleDebugLog.i("GlassSoundbar", "Expanded through ${method.name} flow")
                    }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Native layout failed", it) }
                    if (method.name == "showH") runCatching {
                        val target = chain.thisObject!!
                        val view = native ?: Reflect.field(target, "mOplusVolumeDialogView")!!
                        val settings = showSettings ?: PanelSettings.read(Reflect.field(target, "mContext") as Context)
                        val root = Reflect.field(view, "mDialogView") as android.view.ViewGroup
                        runCatching {
                            (Reflect.field(target, "mRows") as? List<*>)?.filterNotNull()?.forEach {
                                NativeVolumeIconColors.update(it, settings)
                            }
                        }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Volume icon colors refresh failed", it) }
                        if (directExternalExpand) {
                            NativeActions.hide(view)
                        } else {
                            if (settings.enabled && settings.liquidGlassMaterial) {
                                NativeLiquidGlass.attachCollapsedSurfaces(view, settings)
                            } else {
                                NativeLiquidGlass.restoreAll()
                                NativeVolumeSurface.syncCollapsedSliders(view, settings)
                            }
                            NativeVolumeLength.prepareShow(view, settings)
                            root.post {
                                if (settings.enabled && Reflect.field(target, "mExpanded") != true) {
                                    NativeActions.showCollapsed(view, settings)
                                    if (settings.liquidGlassMaterial) {
                                        NativeLiquidGlass.attachCollapsedSurfaces(view, settings)
                                    } else {
                                        NativeVolumeSurface.syncCollapsedSliders(view, settings)
                                    }
                                } else {
                                    NativeActions.hide(view)
                                }
                                NativePanelPosition.apply(view, settings)
                            }
                        }
                    }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Collapsed controls failed", it) }
                    result
                }
            }
            type.declaredMethods.filter { it.name == "startThickAnim" && it.parameterCount == 1 }.forEach { method ->
                hook(method).intercept { chain ->
                    if (chain.getArg(0) as Boolean) {
                        val context = Reflect.field(chain.thisObject!!, "mContext") as Context
                        val settings = PanelSettings.read(context)
                        if (settings.enabled && !settings.autoThin) return@intercept null
                    }
                    chain.proceed()
                }
            }
            // Both ROMs use this entry point exclusively for the two alert-slider
            // instructions, either as an expanded-panel tip or a collapsed toast.
            type.declaredMethods.filter {
                it.name == "isNeedToShowToastUi" && it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType))
            }.forEach { method ->
                hook(method).intercept { chain ->
                    val enabled = runCatching {
                        PanelSettings.read(Reflect.field(chain.thisObject!!, "mContext") as Context).enabled
                    }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Alert-slider tip settings read failed", it) }
                        .getOrDefault(false)
                    if (enabled) null else chain.proceed()
                }
            }
            type.declaredMethods.filter { it.name == "inRangeOfView" && it.parameterCount == 2 }.forEach { method ->
                hook(method).intercept { chain ->
                    val stock = chain.proceed() as Boolean
                    if (stock) true else runCatching {
                        NativeActions.isActionHit(
                            chain.getArg(1) as? android.view.View,
                            chain.getArg(0) as android.view.MotionEvent
                        )
                    }.getOrDefault(false)
                }
            }
            val util = Class.forName("com.oplus.systemui.volume.utils.VolumeLayoutUtil", false, classLoader)
            util.declaredMethods.filter { it.name == "getVolumePanelWidth" }.forEach { method ->
                hook(method).intercept { chain ->
                    NativePanelLayout.activeRoot?.layoutParams?.width ?: chain.proceed()
                }
            }
            val animator = Class.forName("com.oplus.systemui.volume.anim.VolumeItemAnimator", false, classLoader)
            animator.declaredMethods.filter { it.name == "getTranslationY" }.forEach { method ->
                hook(method).intercept { chain ->
                    if (NativePanelLayout.activeRoot != null) 0f else chain.proceed()
                }
            }
            animator.declaredMethods.filter { it.name == "getEndX" }.forEach { method ->
                hook(method).intercept { chain ->
                    if (NativePanelLayout.activeRoot == null) {
                        chain.proceed()
                    } else {
                        val target = runCatching {
                            val holder: Any = chain.getArg(0)
                            val animatorObject = chain.thisObject!!
                            val position = Reflect.call(animatorObject, "resolveHolderStaggerPosition", holder) as Int
                            val itemView = Reflect.field(holder, "itemView") as android.view.View
                            NativePanelLayout.targetRowTranslationPx(position, itemView)?.also { endX ->
                                if (NativePanelLayout.isLeadingRow(position)) NativePanelLayout.activeRoot?.let {
                                    NativePanelMotion.trackLeadingRow(it, itemView, endX)
                                }
                            }
                        }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Exact row placement failed", it) }.getOrNull()
                        target ?: chain.proceed()
                    }
                }
            }
            val adapter = Class.forName("com.oplus.systemui.volume.VolumeListAdapter", false, classLoader)
            adapter.declaredMethods.filter { it.name == "onBindViewHolder" && !it.isBridge }.forEach { method ->
                hook(method).intercept { chain ->
                    val result = chain.proceed()
                    runCatching {
                        val itemView = Reflect.field(chain.getArg(0), "itemView") as android.view.View
                        if (NativePanelLayout.activeRoot != null) {
                            NativePanelLayout.normalizeRows(itemView)
                        } else {
                            val settings = PanelSettings.read(itemView.context)
                            if (settings.enabled) {
                                if (settings.liquidGlassMaterial) {
                                    attachSeekBarsInSubtree(itemView, settings)
                                } else if (!settings.nativeSliderTint ||
                                    kotlin.math.abs(settings.sliderToneFor(itemView.context)) > 0.001f ||
                                    kotlin.math.abs(settings.sliderTintAlphaScale() - 1f) > 0.001f) {
                                    attachSeekBarsInSubtree(itemView, settings)
                                }
                            }
                        }
                    }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Row alignment failed", it) }
                    result
                }
            }
            type.declaredMethods.filter { it.name in listOf("onStateChangedH", "onConnectionStateChanged", "onActiveDeviceChanged", "onBluetoothStateChanged") }.forEach { method ->
                hook(method).intercept { chain ->
                    val result = chain.proceed()
                    runCatching {
                        val target = chain.thisObject!!
                        val native = Reflect.field(target, "mOplusVolumeDialogView")!!
                        val root = Reflect.field(native, "mDialogView") as android.view.ViewGroup
                        root.post {
                            runCatching {
                                NativeActions.refresh(native)
                                if (NativePanelLayout.activeRoot != null) NativePanelLayout.normalizeRows()
                            }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Native action state refresh failed", it) }
                        }
                    }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Native action refresh dispatch failed", it) }
                    result
                }
            }
            val view = Class.forName("com.oplus.systemui.volume.view.OplusVolumeDialogView", false, classLoader)
            if (DeviceProfile.current == DeviceProfile.PLATFORM_BLUR) {
                NativeClockLiquidGlass.initClassLoader(classLoader)
                NativeSystemUiGlass.initClassLoader(classLoader)
                NativeSystemUiGlass.onPluginClassLoaderDiscovered = ::installSystemUiPluginHooks
                installAccessoryHostsHook(view)
                val platform = Class.forName("com.oplusos.systemui.common.blurability.platformblur.PlatformBlurDrawable", false, classLoader)
                hook(platform.getDeclaredMethod("draw", android.graphics.Canvas::class.java)).intercept { chain ->
                    val actual = chain.thisObject as android.graphics.drawable.Drawable
                    val canvas = chain.getArg(0) as android.graphics.Canvas
                    val handled = runCatching {
                        NativeSystemUiGlass.drawNotificationPlatform(actual, canvas) { target ->
                            if (target === canvas) chain.proceed() else chain.proceed(arrayOf(target))
                        }
                    }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Notification liquid glass draw failed", it) }
                        .getOrDefault(false)
                    if (!handled) {
                        NativeMaterial.beforePlatformDraw(actual, canvas)
                        chain.proceed()
                    }
                }
                runCatching {
                    val notifBgExt = Class.forName(
                        "com.oplus.systemui.statusbar.notification.row.NotificationBackgroundViewExtImp",
                        false,
                        classLoader,
                    )
                    notifBgExt.declaredMethods.filter {
                        it.name == "draw" && it.parameterCount == 2 &&
                            it.parameterTypes[0] == android.graphics.Canvas::class.java
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            runCatching {
                                NativeSystemUiGlass.prepareNotification(
                                    chain.thisObject!!,
                                    chain.getArg(1) as? android.graphics.drawable.Drawable,
                                )
                            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Notification liquid glass prepare failed", it) }
                            chain.proceed()
                        }
                    }
                    notifBgExt.declaredMethods.filter {
                        it.name == "getStackedNotificationMaskColor" &&
                            it.parameterCount == 0 &&
                            it.returnType == Int::class.javaPrimitiveType
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val suppress = runCatching {
                                NativeSystemUiGlass.shouldSuppressStackedMask(chain.thisObject!!)
                            }.getOrDefault(false)
                            if (suppress) 0 else chain.proceed()
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "Notification liquid glass hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Notification liquid glass hook unavailable", it) }
                runCatching {
                    val stackingControlClass = Class.forName(
                        "com.oplus.systemui.notification.row.stacking.KeyguardStackingBackgroundControl",
                        false,
                        classLoader,
                    )
                    stackingControlClass.declaredMethods.filter {
                        it.name == "draw" &&
                            it.parameterCount == 2 &&
                            it.parameterTypes[0] == android.graphics.Canvas::class.java &&
                            it.parameterTypes[1] == android.graphics.Rect::class.java
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val suppress = runCatching {
                                NativeSystemUiGlass.shouldSuppressStackedControl(chain.thisObject!!)
                            }.getOrDefault(false)
                            if (suppress) null else chain.proceed()
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "KeyguardStackingBackgroundControl suppress hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "KeyguardStackingBackgroundControl hook unavailable", it) }
                runCatching {
                    val nsslClass = Class.forName(
                        "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout",
                        false,
                        classLoader,
                    )
                    nsslClass.declaredMethods.filter {
                        it.name == "setStatusBarState" &&
                            it.parameterCount == 1 &&
                            it.parameterTypes[0] == Int::class.javaPrimitiveType
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            runCatching {
                                NativeSystemUiGlass.onStatusBarStateChanged(chain.getArg(0) as Int)
                            }
                            chain.proceed()
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "NotificationStackScrollLayout state tracker hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "NotificationStackScrollLayout hook unavailable", it) }
                runCatching {
                    val viewBlurManagerClass = Class.forName(
                        "com.oplus.systemui.notification.blur.ViewBlurManager",
                        false,
                        classLoader,
                    )
                    viewBlurManagerClass.declaredMethods.filter {
                        it.name == "blurForHeadsUp" && it.parameterCount == 2 &&
                            android.view.View::class.java.isAssignableFrom(it.parameterTypes[0]) &&
                            it.parameterTypes[1] == Boolean::class.javaPrimitiveType
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val targetView = chain.getArg(0) as? android.view.View
                            val isPinning = chain.getArg(1) as Boolean
                            val handled = targetView != null &&
                                NativeSystemUiGlass.shouldUsePlatformBlurForHeadsUp(targetView) &&
                                NativeSystemUiGlass.ensureHeadsUpPlatformBlur(chain.thisObject!!, targetView, isPinning)
                            if (handled) null else chain.proceed()
                        }
                    }
                    viewBlurManagerClass.declaredMethods.filter {
                        it.name == "cancelBlurForHeadsUp" && it.parameterCount == 2 &&
                            android.view.View::class.java.isAssignableFrom(it.parameterTypes[0])
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val result = chain.proceed()
                            (chain.getArg(0) as? android.view.View)?.let { targetView ->
                                NativeSystemUiGlass.onHeadsUpBlurCancelled(chain.thisObject!!, targetView)
                            }
                            result
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "HeadsUp & FullScreenBanner liquid glass blur hook installed")
                    viewBlurManagerClass.declaredMethods.filter {
                        it.name == "refreshHeadsUpMotionMixByProgress" && it.parameterCount == 2
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val result = chain.proceed()
                            runCatching {
                                val proxy = chain.getArg(0) ?: return@runCatching
                                NativeLiquidGlass.updateBannerProgress(proxy, chain.getArg(1) as Float)
                            }
                            result
                        }
                    }
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "HeadsUp ViewBlurManager hook unavailable", it) }
                runCatching {
                    val material = Class.forName(
                        "com.oplus.systemui.notification.row.material.NotificationMaterialColorExImpl",
                        false, classLoader,
                    )
                    material.declaredMethods.filter {
                        it.name == "applyColorTransition" && it.parameterCount == 3 &&
                            it.parameterTypes[2] == Float::class.javaPrimitiveType
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val result = chain.proceed()
                            runCatching {
                                val row = chain.getArg(0) ?: return@runCatching
                                if (Reflect.call(row, "isHeadsUpState") != true) return@runCatching
                                val bg = Reflect.fieldOrNull(row, "mBackgroundNormal") ?: return@runCatching
                                val ext = Reflect.call(bg, "getExt") ?: return@runCatching
                                val proxy = Reflect.call(ext, "getViewBlurProxy") ?: return@runCatching
                                NativeLiquidGlass.updateBannerProgress(proxy, chain.getArg(2) as Float)
                            }
                            result
                        }
                    }
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Banner material transition unavailable", it) }
                runCatching {
                    val platformBlurMgrClass = Class.forName(
                        "com.oplus.systemui.panelanimation.platformblur.PlatformBlurManagerImpl",
                        false,
                        classLoader,
                    )
                    platformBlurMgrClass.declaredMethods.filter {
                        it.name == "pauseBlur" && it.parameterCount == 2 &&
                            it.parameterTypes[1] == Boolean::class.javaPrimitiveType
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            NativeSystemUiGlass.capturePlatformBlurManager(chain.thisObject)
                            val force = chain.getArg(1) as Boolean
                            if (!force && NativeSystemUiGlass.hasActiveFloatingPlatformBlur()) {
                                NativeSystemUiGlass.ensureFloatingBlurResumed(manager = chain.thisObject)
                                null
                            } else {
                                chain.proceed()
                            }
                        }
                    }
                    platformBlurMgrClass.declaredMethods.filter {
                        it.name == "updatePlatformBlurState" && it.parameterCount == 1
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            NativeSystemUiGlass.capturePlatformBlurManager(chain.thisObject)
                            val result = chain.proceed()
                            if (NativeSystemUiGlass.hasActiveFloatingPlatformBlur()) {
                                NativeSystemUiGlass.ensureFloatingBlurResumed(manager = chain.thisObject)
                            }
                            result
                        }
                    }
                    platformBlurMgrClass.declaredMethods.filter {
                        (it.name == "setPlatformBlurMode" && it.parameterCount == 1) ||
                            (it.name == "applyVolumeMotionFrequency" && it.parameterCount == 0)
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            NativeSystemUiGlass.capturePlatformBlurManager(chain.thisObject)
                            val result = chain.proceed()
                            if (NativeSystemUiGlass.hasActiveFloatingPlatformBlur() ||
                                NativeSystemUiGlass.shouldOverrideGlobalBlurFrequency(chain.thisObject)
                            ) {
                                NativeSystemUiGlass.applyFloatingMotionFrequency(manager = chain.thisObject)
                            }
                            result
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "PlatformBlurManagerImpl floating live blur hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "PlatformBlurManagerImpl hook unavailable", it) }
                runCatching {
                    val seedlingPluginManagerClass = Class.forName(
                        "com.oplus.systemui.statusbar.seeding.SeedlingPluginManager",
                        false,
                        classLoader,
                    )
                    seedlingPluginManagerClass.declaredMethods.filter {
                        (it.name == "onPluginConnected" && it.parameterCount == 2) ||
                            (it.name == "onPluginConnectedImpl" && it.parameterCount == 2) ||
                            (it.name == "setSeedlingPlugin" && it.parameterCount == 1) ||
                            (it.name == "getSeedlingPlugin" && it.parameterCount == 0)
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            if (method.parameterCount >= 1) {
                                chain.getArg(0)?.javaClass?.classLoader?.let(::installSystemUiPluginHooks)
                            }
                            val result = chain.proceed()
                            if (method.name == "getSeedlingPlugin" && result != null) {
                                result.javaClass.classLoader?.let(::installSystemUiPluginHooks)
                            }
                            result
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "SeedlingPluginManager early plugin discovery hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "SeedlingPluginManager hook unavailable", it) }
                runCatching {
                    val proxyClass = Class.forName(
                        "com.oplusos.systemui.common.blurability.ViewBlurProxy",
                        false,
                        classLoader,
                    )
                    proxyClass.declaredMethods.filter {
                        (it.name == "getBlurDrawable" && it.parameterCount == 1) ||
                            (it.name == "getStackBlurDrawable" && it.parameterCount == 2)
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val result = chain.proceed()
                            if (result is android.graphics.drawable.Drawable) {
                                runCatching { NativeSystemUiGlass.registerPlatformBlur(chain.thisObject!!, result) }
                            }
                            result
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "ViewBlurProxy platform drawable tracker installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "ViewBlurProxy tracker unavailable", it) }
                runCatching {
                    val scrimEx = Class.forName(
                        "com.oplus.systemui.statusbar.phone.ScrimControllerExImp",
                        false,
                        classLoader,
                    )
                    scrimEx.declaredMethods.filter {
                        it.name == "updateBehindMixConfig" && it.parameterCount == 0
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val result = chain.proceed()
                            runCatching { NativeSystemUiGlass.onScrimBehindUpdated(chain.thisObject!!) }
                                .onFailure { ModuleDebugLog.w("GlassSoundbar", "Scrim backdrop overlay sync failed", it) }
                            result
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "Scrim backdrop overlay hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Scrim backdrop overlay hook unavailable", it) }
                runCatching {
                    val scrimViewEx = Class.forName(
                        "com.oplus.systemui.scrim.ScrimViewExImp",
                        false,
                        classLoader,
                    )
                    scrimViewEx.declaredMethods.filter {
                        it.name == "setBlurAmount" && it.parameterCount == 2 &&
                            it.parameterTypes[0] == Float::class.javaPrimitiveType
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val result = chain.proceed()
                            runCatching {
                                NativeSystemUiGlass.onScrimBlurAmount(
                                    chain.thisObject!!,
                                    chain.getArg(0) as Float,
                                )
                            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Scrim live blur/overlay sync failed", it) }
                            result
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "ScrimViewExImp live blur hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "ScrimViewExImp live blur hook unavailable", it) }
                runCatching {
                    val scrimViewClass = Class.forName(
                        "com.android.systemui.scrim.ScrimView",
                        false,
                        classLoader,
                    )
                    scrimViewClass.declaredMethods.filter {
                        it.name == "onDraw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val view = chain.thisObject as android.view.View
                            val canvas = chain.getArg(0) as android.graphics.Canvas
                            val handled = runCatching {
                                NativeSystemUiGlass.onScrimDraw(view, canvas) { target ->
                                    if (target === canvas) chain.proceed() else chain.proceed(arrayOf(target))
                                }
                            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "ScrimView backdrop capture failed", it) }
                                .getOrDefault(false)
                            if (!handled) chain.proceed()
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "ScrimView backdrop capture hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "ScrimView backdrop capture hook unavailable", it) }
                runCatching {
                    val baseDrawableClass = Class.forName(
                        "com.oplus.posteffect.drawable.BaseDrawable",
                        false,
                        classLoader,
                    )
                    baseDrawableClass.declaredMethods.filter {
                        it.name == "access\$updatePosition" &&
                            it.parameterCount == 3 &&
                            it.parameterTypes[0] == baseDrawableClass &&
                            it.parameterTypes[1] == android.graphics.Rect::class.java &&
                            it.parameterTypes[2] == Long::class.javaPrimitiveType
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val drawable = chain.getArg(0)
                            val rect = chain.getArg(1) as? android.graphics.Rect
                            if (drawable != null && rect != null) {
                                NativeSystemUiGlass.sanitizeScrimBlurPosition(drawable, rect)
                            }
                            chain.proceed()
                        }
                    }
                    installBaseDrawableDrawHook(classLoader)
                    ModuleDebugLog.i("GlassSoundbar", "BaseDrawable scrim position guard & direct blur hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "BaseDrawable hooks unavailable", it) }
                runCatching {
                    val pinHolderClass = Class.forName(
                        "com.coui.appcompat.passworddial.material.PasswordDialKeyBlurHolder",
                        false,
                        classLoader,
                    )
                    pinHolderClass.declaredMethods.filter {
                        it.name == "applyAllParams" && it.parameterCount == 2
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val result = chain.proceed()
                            val blurDrawable = chain.getArg(0) as? android.graphics.drawable.Drawable
                            if (blurDrawable != null) {
                                runCatching { NativeSystemUiGlass.syncPasswordDialKey(chain.thisObject!!, blurDrawable) }
                                    .onFailure { ModuleDebugLog.w("GlassSoundbar", "Lockscreen PIN key liquid glass failed", it) }
                            }
                            result
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "Lockscreen PIN keypad liquid glass hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Lockscreen PIN keypad hook unavailable", it) }
                runCatching {
                    val capsuleHelperClass = Class.forName(
                        "com.oplus.systemui.notification.lockscreen.capsule.CapsuleBackgroundHelper",
                        false,
                        classLoader,
                    )
                    capsuleHelperClass.declaredMethods.filter {
                        it.name == "drawCapsuleBg" && it.parameterCount == 2 &&
                            it.parameterTypes[0] == android.view.View::class.java &&
                            it.parameterTypes[1] == android.graphics.Canvas::class.java
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val host = chain.getArg(0) as? android.view.View
                            if (host != null) {
                                runCatching { NativeSystemUiGlass.prepareLockscreenCapsule(chain.thisObject!!, host) }
                                    .onFailure { ModuleDebugLog.w("GlassSoundbar", "Lockscreen capsule liquid glass failed", it) }
                            }
                            chain.proceed()
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "Lockscreen capsule liquid glass hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Lockscreen capsule hook unavailable", it) }
                runCatching {
                    val capsuleStrokeViewClass = Class.forName(
                        "com.oplus.systemui.notification.lockscreen.capsule.stroke.StrokeView",
                        false,
                        classLoader,
                    )
                    capsuleStrokeViewClass.declaredMethods.filter {
                        it.name == "onDraw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val view = chain.thisObject as? android.view.View
                            if (NativeSystemUiGlass.shouldHideLockscreenStroke(view?.context)) null else chain.proceed()
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "Lockscreen capsule StrokeView hide hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Lockscreen capsule StrokeView hook unavailable", it) }
                runCatching {
                    val immersiveBgClass = Class.forName(
                        "com.oplus.systemui.notification.lockscreen.immersive.OplusImmersiveBgContainer",
                        false,
                        classLoader,
                    )
                    immersiveBgClass.declaredMethods.filter {
                        it.name == "showView" && it.parameterCount >= 1 &&
                            android.view.View::class.java.isAssignableFrom(it.parameterTypes[0])
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val targetView = chain.getArg(0) as? android.view.View
                            if (targetView != null) {
                                discoverPluginClassLoaderInSubtree(targetView)
                            }
                            chain.proceed()
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "OplusImmersiveBgContainer plugin discovery hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "OplusImmersiveBgContainer hook unavailable", it) }
                runCatching {
                    val customRowClass = Class.forName(
                        "com.oplus.systemui.statusbar.notification.customcard.OplusCustomRow",
                        false,
                        classLoader,
                    )
                    customRowClass.declaredMethods.filter {
                        (it.name == "setNewSeedlingView" && it.parameterCount == 1 &&
                            android.view.View::class.java.isAssignableFrom(it.parameterTypes[0])) ||
                            (it.name == "onAttachedToWindow" && it.parameterCount == 0)
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            if (method.name == "setNewSeedlingView") {
                                (chain.getArg(0) as? android.view.View)?.let { discoverPluginClassLoaderInSubtree(it) }
                                chain.proceed()
                            } else {
                                val result = chain.proceed()
                                (chain.thisObject as? android.view.View)?.let { discoverPluginClassLoaderInSubtree(it) }
                                result
                            }
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "OplusCustomRow plugin discovery hook installed")
                    // Seedling rows call the Kotlin companion directly after drawing their children.
                    // Skip just that light pass, including when ART inlines the static accessor.
                    val companion = Class.forName(
                        "com.oplus.systemui.notification.material.NotificationSpotLightDelegate\$Companion",
                        false,
                        classLoader,
                    )
                    companion.declaredMethods.filter {
                        it.name == "draw" && it.parameterCount == 3 &&
                            it.parameterTypes[0] == android.view.View::class.java &&
                            it.parameterTypes[1] == android.graphics.Canvas::class.java &&
                            it.returnType == Void.TYPE
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val row = chain.getArg(0) as? android.view.View
                            if (row != null && customRowClass.isInstance(row) &&
                                NativeSystemUiGlass.shouldHideStrokeForView(row)
                            ) null else chain.proceed()
                        }
                    }
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "OplusCustomRow discovery or light hook unavailable", it) }
                runCatching {
                    val bottomAreaBinder = Class.forName(
                        "com.oplus.systemui.keyguard.ui.binder.OplusKeyguardBottomAreaViewBinder",
                        false,
                        classLoader,
                    )
                    bottomAreaBinder.declaredMethods.filter {
                        it.name == "access\$updateButton" && it.parameterCount >= 3 &&
                            android.widget.ImageView::class.java.isAssignableFrom(it.parameterTypes[2])
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val button = chain.getArg(2) as? android.view.View
                            if (button != null) {
                                installBaseDrawableDrawHook(button.javaClass.classLoader)
                            }
                            chain.proceed()
                        }
                    }
                    bottomAreaBinder.declaredMethods.filter {
                        it.name == "bind" && it.parameterCount >= 5
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val result = chain.proceed()
                            val styleController = chain.getArg(4)
                            if (styleController != null) {
                                runCatching {
                                    (Reflect.call(styleController, "getStartButton") as? android.view.View)
                                        ?.let { installBaseDrawableDrawHook(it.javaClass.classLoader) }
                                    (Reflect.call(styleController, "getEndButton") as? android.view.View)
                                        ?.let { installBaseDrawableDrawHook(it.javaClass.classLoader) }
                                }
                            }
                            result
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "KeyguardClockBase plugin BaseDrawable hook bridge installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "KeyguardClockBase plugin hook bridge unavailable", it) }
                runCatching {
                    val styleClockClass = Class.forName(
                        "com.oplus.systemui.keyguard.view.CustomOplusKeyguardStyleClock",
                        false,
                        classLoader,
                    )
                    styleClockClass.declaredMethods.filter {
                        (it.name == "onAttachedToWindow" && it.parameterCount == 0) ||
                            (it.name == "setAlpha" && it.parameterCount == 1) ||
                            (it.name == "setInnerAlpha" && it.parameterCount == 1)
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val result = chain.proceed()
                            if (hookedClockLoaders.isEmpty()) {
                                val clockRoot = chain.thisObject as? android.view.View
                                if (clockRoot != null && !discoverClockPluginInSubtree(clockRoot) && method.name == "onAttachedToWindow") {
                                    watchClockPluginAddition(clockRoot)
                                }
                            }
                            result
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "CustomOplusKeyguardStyleClock plugin discovery hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "CustomOplusKeyguardStyleClock hook unavailable", it) }
                runCatching {
                    val strokeClass = Class.forName(
                        "com.oplus.systemui.qs.base.widget.LightStyleStrokeDrawable",
                        false,
                        classLoader,
                    )
                    strokeClass.declaredMethods.filter {
                        it.name == "draw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val proxy = runCatching { Reflect.call(chain.thisObject!!, "getViewBlurProxy") }.getOrNull()
                            val host = runCatching { proxy?.let { Reflect.call(it, "getView") as? android.view.View } }.getOrNull()
                            val hasStrokeProxy = runCatching { Reflect.field(chain.thisObject!!, "strokeShaderProxy") != null }.getOrDefault(false)
                            if (hasStrokeProxy && NativeSystemUiGlass.shouldHideControlCenterStroke(host?.context)) {
                                null
                            } else {
                                chain.proceed()
                            }
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "QS LightStyleStrokeDrawable hide hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "QS LightStyleStrokeDrawable hook unavailable", it) }
                runCatching {
                    val spotLightClass = Class.forName(
                        "com.oplus.systemui.notification.material.NotificationSpotLightDelegate",
                        false,
                        classLoader,
                    )
                    spotLightClass.declaredMethods.filter {
                        (it.name == "draw" && it.parameterCount >= 2 &&
                            it.parameterTypes[0] == android.view.View::class.java) ||
                            (it.name == "access\$drawInternal" && it.parameterCount >= 3 &&
                                it.parameterTypes[1] == android.view.View::class.java)
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val viewArgIdx = if (method.name == "access\$drawInternal") 1 else 0
                            val view = chain.getArg(viewArgIdx) as? android.view.View
                            if (NativeSystemUiGlass.shouldHideStrokeForView(view)) null else chain.proceed()
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "NotificationSpotLightDelegate hide hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "NotificationSpotLightDelegate hook unavailable", it) }
                runCatching {
                    val shadowEdgeClass = Class.forName(
                        "com.coui.appcompat.shadowedge.COUIShadowEdgeDrawable",
                        false,
                        classLoader,
                    )
                    shadowEdgeClass.declaredMethods.filter {
                        it.name == "draw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val drawable = chain.thisObject as? android.graphics.drawable.Drawable
                            val host = drawable?.callback as? android.view.View
                            val isVolume = host != null && host.javaClass.name.startsWith("com.oplus.systemui.volume.")
                            if (!isVolume && NativeSystemUiGlass.shouldHideStrokeForView(host)) {
                                null
                            } else {
                                chain.proceed()
                            }
                        }
                    }
                    val shadowEdgeUtilsClass = Class.forName(
                        "com.oplus.systemui.notification.material.NotificationMaterialShadowEdgeUtils",
                        false,
                        classLoader,
                    )
                    shadowEdgeUtilsClass.declaredMethods.filter {
                        it.name == "isShadowEdgeEnabled" && it.parameterCount == 1 &&
                            it.returnType == Boolean::class.javaPrimitiveType
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val ctx = chain.getArg(0) as? Context
                            if (NativeSystemUiGlass.shouldHideNotificationStroke(ctx)) false else chain.proceed()
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "COUIShadowEdgeDrawable hide hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "COUIShadowEdgeDrawable hook unavailable", it) }
                runCatching {
                    val couiSpotLightClass = Class.forName(
                        "com.coui.appcompat.spotlight.COUISpotLightEffectDrawable",
                        false,
                        classLoader,
                    )
                    couiSpotLightClass.declaredMethods.filter {
                        it.name == "draw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val drawable = chain.thisObject as? android.graphics.drawable.Drawable
                            // The light can sit inside another drawable of the tile.
                            var owner: Any? = drawable?.callback
                            repeat(4) { (owner as? android.graphics.drawable.Drawable)?.let { owner = it.callback } }
                            val host = owner as? android.view.View
                            val isVolume = host != null && host.javaClass.name.startsWith("com.oplus.systemui.volume.")
                            if (!isVolume && NativeSystemUiGlass.shouldHideStrokeForView(host) &&
                                !NativeSystemUiGlass.keepsStockPressLight(host)
                            ) {
                                null
                            } else {
                                chain.proceed()
                            }
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "COUISpotLightEffectDrawable hide hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "COUISpotLightEffectDrawable hook unavailable", it) }
                runCatching {
                    val notifParamsClass = Class.forName(
                        "com.oplus.systemui.notification.blur.NotificationPlatFormBlurParamsManager",
                        false,
                        classLoader,
                    )
                    notifParamsClass.declaredMethods.filter {
                        it.name == "getGradientStrokeLineParams" ||
                            it.name == "getInnerShadowParams" ||
                            it.name == "getKeyguardStackingGradientStrokeLineParams" ||
                            it.name == "getKeyguardStackingInnerShadowParams" ||
                            it.name == "applyAodProgressToCapsule" ||
                            it.name == "applyAodProgressToNotificationBlurParams" ||
                            it.name == "updateGradientStrokeLineParamsForNotificationSize" ||
                            it.name == "updateInnerShadowParamsForNotificationSize"
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val hide = if (method.name == "applyAodProgressToCapsule" ||
                                method.name.startsWith("getKeyguardStacking")
                            ) {
                                NativeSystemUiGlass.shouldHideLockscreenStroke(null) ||
                                    NativeSystemUiGlass.shouldHideNotificationStroke(null)
                            } else {
                                NativeSystemUiGlass.shouldHideNotificationStroke(null)
                            }
                            if (hide) {
                                if (method.returnType == Boolean::class.javaPrimitiveType) false else null
                            } else {
                                chain.proceed()
                            }
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "NotificationPlatFormBlurParamsManager stroke hide hook installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "NotificationPlatFormBlurParamsManager hook unavailable", it) }
                runCatching {
                    val mediaBgClass = Class.forName(
                        "com.oplus.systemui.qs.media.multilight.OplusQsMediaBackgroundDrawable",
                        false,
                        classLoader,
                    )
                    mediaBgClass.declaredMethods.filter {
                        it.name == "applyShadowAndOutlineLight" && it.parameterCount == 2 &&
                            it.parameterTypes[0] == Int::class.javaPrimitiveType
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val color = chain.getArg(0) as Int
                            runCatching { NativeSystemUiGlass.onMediaCoverColor(color) }
                            chain.proceed()
                        }
                    }
                    mediaBgClass.declaredMethods.filter { it.name.startsWith("clearLight") }.forEach { method ->
                        hook(method).intercept { chain ->
                            runCatching { NativeSystemUiGlass.onMediaCoverCleared() }
                            chain.proceed()
                        }
                    }
                    val multiLightClass = Class.forName(
                        "com.oplus.systemui.qs.media.multilight.MultiLightDrawable",
                        false,
                        classLoader,
                    )
                    multiLightClass.declaredMethods.filter {
                        it.name == "draw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
                    }.forEach { method ->
                        hook(method).intercept { chain ->
                            val ctx = runCatching { Reflect.field(chain.thisObject!!, "context") as? Context }.getOrNull()
                                ?: runCatching {
                                    val activityThread = Class.forName("android.app.ActivityThread")
                                    activityThread.getDeclaredMethod("currentApplication").invoke(null) as? Context
                                }.getOrNull()
                            if (NativeSystemUiGlass.shouldHideControlCenterStroke(ctx)) null else chain.proceed()
                        }
                    }
                    ModuleDebugLog.i("GlassSoundbar", "Media album-art highlight & MultiLightDrawable hooks installed")
                }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Media album-art highlight hooks unavailable", it) }
                val button = Class.forName("com.oplus.systemui.volume.view.OplusVolumeSideAccessoryButton", false, classLoader)
                // These icons keep QS animation colors and the active DND tint.
                // Let the native control own touch/light, but only stock icons use its tint writer.
                hook(button.getDeclaredMethod("refreshIconTintForPlatformBlur")).intercept { chain ->
                    if (NativeActions.isAddedNativeButton(chain.thisObject)) null else chain.proceed()
                }
                view.declaredMethods.filter {
                    it.name == "refreshVolumeSpotLightType" || it.name == "access\$refreshVolumeSpotLight" ||
                        it.name == "access\$refreshVolumeBlurLight"
                }.forEach { method ->
                    hook(method).intercept { chain ->
                        val result = chain.proceed()
                        runCatching {
                            val native = if (java.lang.reflect.Modifier.isStatic(method.modifiers)) chain.getArg(0) else chain.thisObject!!
                            NativeActions.refreshButtonEffects(native)
                        }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Side accessory effects refresh failed", it) }
                        result
                    }
                }
                val writer = Class.forName("com.oplus.systemui.volume.utils.material.VolumeBlurConfigWriter", false, classLoader)
                writer.declaredMethods.filter {
                    it.name == "writePanelPlatform" || it.name == "writeBarPlatform" ||
                        it.name == "writeProgressPlatform" || it.name == "writeSideAccessoryPlatform" ||
                        it.name == "writeSettingsPlatform"
                }.forEach { method ->
                    hook(method).intercept { chain ->
                        val result = chain.proceed()
                        runCatching { NativePanelLayout.restoreMaterialAfterNativeRefresh(chain.getArg(0)) }
                            .onFailure { ModuleDebugLog.e("GlassSoundbar", "Panel material restore after native refresh failed", it) }
                        result
                    }
                }
                val slider = Class.forName("com.oplus.systemui.volume.OplusVolumeSeekBar", false, classLoader)
                slider.declaredMethods.filter {
                    (it.name == "ensureProgressPlatformBlur" || it.name == "assignProgressPlatformBlur") &&
                        it.parameterCount == 0
                }.forEach { method ->
                    hook(method).intercept { chain ->
                        val result = chain.proceed()
                        runCatching {
                            val seekBar = chain.thisObject as android.view.View
                            val settings = PanelSettings.read(seekBar.context)
                            NativeVolumeSurface.bindSlider(
                                seekBar,
                                settings.enabled && settings.liquidGlassMaterial,
                                settings,
                            )
                        }
                            .onFailure { ModuleDebugLog.e("GlassSoundbar", "Volume bar material binding failed", it) }
                        result
                    }
                }
            }
            runCatching {
                val slider = Class.forName("com.oplus.systemui.volume.OplusVolumeSeekBar", false, classLoader)
                val drawMethod = slider.declaredMethods.firstOrNull {
                    it.name == "draw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
                } ?: slider.declaredMethods.firstOrNull {
                    it.name == "onDraw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
                }
                if (drawMethod != null) {
                    hook(drawMethod).intercept { chain ->
                        val result = chain.proceed()
                        runCatching {
                            val seekBar = chain.thisObject as android.view.View
                            val canvas = chain.getArg(0) as android.graphics.Canvas
                            GlassLightField.drawOverSlider(seekBar, canvas)
                            NativeVolumePercentage.drawAfter(seekBar, canvas)
                        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Volume percentage draw failed", it) }
                        result
                    }
                }
            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Volume percentage hook unavailable", it) }
            runCatching {
                val qsSlider = Class.forName(
                    "com.oplus.systemui.qs.base.seek.OplusQsVerticalSeekBar",
                    false,
                    classLoader,
                )
                val drawMethod = qsSlider.declaredMethods.firstOrNull {
                    it.name == "draw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
                } ?: qsSlider.declaredMethods.firstOrNull {
                    it.name == "onDraw" && it.parameterTypes.contentEquals(arrayOf(android.graphics.Canvas::class.java))
                }
                if (drawMethod != null) {
                    hook(drawMethod).intercept { chain ->
                        val seekBar = chain.thisObject as? android.view.View
                        val canvas = chain.getArg(0) as? android.graphics.Canvas
                        if (seekBar == null || canvas == null) {
                            chain.proceed()
                        } else {
                            var result: Any? = null
                            var proceeded = false
                            runCatching {
                                NativeVolumePercentage.drawControlCenterSlider(seekBar, canvas) {
                                    proceeded = true
                                    result = chain.proceed()
                                }
                            }.onFailure {
                                ModuleDebugLog.w("GlassSoundbar", "Control Center slider draw hook failed", it)
                                if (!proceeded) result = chain.proceed()
                            }
                            result
                        }
                    }
                }
            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Control Center slider percentage hook unavailable", it) }
            runCatching {
                val quickEntrance = Class.forName(
                    "com.oplus.systemui.plugins.qs.quickentrance.OplusQSQuickEntranceComponent",
                    false,
                    classLoader,
                )
                val targetNames = setOf(
                    "onInit",
                    "onViewAttached",
                    "setListening",
                    "updateResource",
                    "updateEditRedView",
                    "onExitEditMode",
                    "onThemeApplied",
                    "updateQuickEntranceDrawable",
                )
                quickEntrance.declaredMethods.filter {
                    it.name in targetNames || it.name.startsWith("updateVisibility")
                }.forEach { method ->
                    hook(method).intercept { chain ->
                        val result = chain.proceed()
                        runCatching {
                            chain.thisObject?.let(NativeControlCenterHeader::syncQuickEntrance)
                        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Control Center header sync failed", it) }
                        result
                    }
                }
            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Control Center quick entrance hook unavailable", it) }
            runCatching {
                val qsFooter = Class.forName(
                    "com.oplus.systemui.qs.OplusQSFooterImpl",
                    false,
                    classLoader,
                )
                val targetNames = setOf(
                    "onFinishInflate",
                    "setListening",
                    "updateEverything",
                    "updateUi",
                    "updateActionViews",
                )
                qsFooter.declaredMethods.filter { it.name in targetNames }.forEach { method ->
                    hook(method).intercept { chain ->
                        val result = chain.proceed()
                        runCatching {
                            (chain.thisObject as? android.view.View)?.let(NativeControlCenterHeader::syncFooter)
                        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "QS footer header sync failed", it) }
                        result
                    }
                }
            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "QS footer hook unavailable", it) }
            val blurDrawable = Class.forName("com.oplusos.systemui.common.blurability.drawable.AutoBlurDrawable", false, classLoader)
            blurDrawable.declaredMethods.filter { it.name == "draw" && it.parameterCount == 1 }.forEach { method ->
                hook(method).intercept { chain ->
                    val background = chain.thisObject as android.graphics.drawable.Drawable
                    val canvas = chain.getArg(0) as android.graphics.Canvas
                    runCatching { NativeSystemUiGlass.prepareAutoBlur(background) }
                        .onFailure { ModuleDebugLog.w("GlassSoundbar", "Control Center liquid glass prepare failed", it) }
                    runCatching { NativeVolumeSurface.beforeDraw(background) }
                        .onFailure { ModuleDebugLog.e("GlassSoundbar", "Expanded surface draw sync failed", it) }
                    NativePanelMotion.applyBackgroundBounds(background)
                    NativeMaterial.drawBackground(background, canvas) { target ->
                        if (target === canvas) chain.proceed() else chain.proceed(arrayOf(target))
                    }
                }
            }
            view.declaredMethods.filter { it.name == "showOrHideAnimation" }.forEach { method ->
                hook(method).intercept { chain ->
                    val result = chain.proceed()
                    runCatching {
                        val native = chain.thisObject!!
                        val root = Reflect.field(native, "mDialogView") as android.view.View
                        val settings = PanelSettings.read(root.context)
                        if (settings.enabled) {
                            if (chain.getArg(1) as Boolean) {
                                NativePanelPosition.apply(native, settings)
                                NativePanelMotion.show(root)
                            }
                            else NativePanelMotion.hide(root, NativePanelLayout.collapsedPanelWidth())
                        }
                    }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Panel morph failed", it) }
                    result
                }
            }
            view.declaredMethods.filter { it.name == "initDialog" }.forEach { method ->
                hook(method).intercept { chain ->
                    val native = chain.thisObject!!
                    val settings = PanelSettings.read(Reflect.field(native, "context") as Context)
                    onRight = if (settings.enabled) !settings.leftSide else stockRight
                    if (NativePanelLayout.activeNative === native) NativePanelLayout.restore(native)
                    else {
                        NativeActions.hide(native)
                        (Reflect.field(native, "mDialogView") as? android.view.View)?.let(NativePanelMotion::cancel)
                    }
                    val result = chain.proceed()
                    layoutSides[native] = onRight
                    NativePanelMotion.setSide(Reflect.field(native, "mDialogView") as android.view.View, !onRight)
                    NativePanelPosition.attach(native)
                    NativeVolumeLength.apply(native, settings)
                    ModuleDebugLog.i("GlassSoundbar", "Native volume layout side=${if (onRight) "right" else "left"}")
                    result
                }
            }
            view.declaredMethods.filter { it.name == "updateAppVolumeAdjust" }.forEach { method ->
                hook(method).intercept { chain ->
                    val native = chain.thisObject!!
                    val collapsed = NativePanelLayout.activeNative !== native
                    // The ROM recalculates its own landscape length here. Start from
                    // the unscaled height, then scale the newly calculated native value.
                    if (collapsed) runCatching { NativeVolumeLength.restore(native) }
                        .onFailure { ModuleDebugLog.e("GlassSoundbar", "Native volume length restore failed", it) }
                    val result = chain.proceed()
                    if (collapsed) runCatching {
                        NativeVolumeLength.apply(native, PanelSettings.read(Reflect.field(native, "context") as Context))
                    }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Native volume length failed", it) }
                    result
                }
            }
            val insetsListener = Class.forName(
                "com.oplus.systemui.volume.view.OplusVolumeDialogView\$getSeekbarInternalInsetsListener\$1",
                false,
                classLoader
            )
            insetsListener.declaredMethods.filter { it.name == "onComputeInternalInsets" && it.parameterCount == 1 }.forEach { method ->
                hook(method).intercept { chain ->
                    val result = chain.proceed()
                    runCatching {
                        val owner = Reflect.field(chain.thisObject!!, "this\$0") ?: return@runCatching
                        val more = Reflect.field(owner, "mMoreRowStreamLl") as? android.view.View ?: return@runCatching
                        NativeActions.extendTouchableRegion(more, chain.getArg(0))
                    }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Touchable region extension failed", it) }
                    result
                }
            }
            view.declaredMethods.filter { it.name == "showSliderVolume" }.forEach { method ->
                hook(method).intercept { chain ->
                    runCatching { NativeActions.setWindowTouchThrough(chain.thisObject!!, false) }
                        .onFailure { ModuleDebugLog.e("GlassSoundbar", "Window touch restore failed", it) }
                    chain.proceed()
                }
            }
            view.declaredMethods.filter { it.name == "dismissH" }.forEach { method ->
                hook(method).intercept { chain ->
                    runCatching {
                        val native = chain.thisObject!!
                        val root = Reflect.field(native, "mDialogView") as android.view.View
                        if (!PanelSettings.read(root.context).enabled) return@runCatching
                        NativeActions.setWindowTouchThrough(native, true)
                        // Keep injected collapsed controls visible and mirror the
                        // ROM accessory animation until SystemUI finishes hide.
                        NativeActions.beginDismiss(native)
                    }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Dismiss animation sync failed", it) }
                    chain.proceed()
                }
            }
            view.declaredMethods.filter { it.name == "doAfterHide" }.forEach { method ->
                hook(method).intercept { chain ->
                    runCatching {
                        val native = chain.thisObject!!
                        (Reflect.field(native, "mDialogView") as? android.view.View)?.let(NativePanelMotion::cancel)
                        NativePanelLayout.detachMaterialEdge(native)
                    }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Panel morph cleanup failed", it) }
                    val result = chain.proceed()
                    runCatching {
                        NativeActions.hide(chain.thisObject!!)
                        NativeLiquidGlass.discardDisplayLists()
                    }
                        .onFailure { ModuleDebugLog.e("GlassSoundbar", "Dismiss final cleanup failed", it) }
                    result
                }
            }
            view.declaredMethods.filter { it.name == "setExpandSuperVolumeAnim" }.forEach { method ->
                hook(method).intercept { chain ->
                    if (NativePanelLayout.activeNative === chain.thisObject) null else chain.proceed()
                }
            }
            runCatching {
                view.declaredMethods.filter { it.name == "watchPanelExpandCompletion" && it.parameterCount == 0 }.forEach { method ->
                    hook(method).intercept { chain ->
                        val result = chain.proceed()
                        runCatching {
                            val native = chain.thisObject!!
                            val target = Reflect.field(native, "volumeInteractor") ?: return@runCatching
                            if (Reflect.field(target, "mExpanded") != true) return@runCatching
                            if (!NativePanelLayout.needsExpandSync(native)) return@runCatching
                            val context = Reflect.field(target, "mContext") as Context
                            val settings = PanelSettings.read(context)
                            if (!settings.enabled) return@runCatching
                            if (NativePanelLayout.activeNative !== native && Reflect.call(native, "isDismissing") != true) {
                                NativePanelLayout.applyOrDefer(native, settings)
                            }
                            if (NativePanelLayout.activeNative === native) {
                                NativePanelLayout.hideTitle(native)
                            }
                        }.onFailure { ModuleDebugLog.e("GlassSoundbar", "External expand completion sync failed", it) }
                        result
                    }
                }
            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Watch panel expand completion hook unavailable", it) }
            hookLog(Log.INFO, "GlassSoundbar", "Native-only volume hooks installed; no overlay or simulated controls")
        } catch (t: Throwable) { hookLog(Log.ERROR, "GlassSoundbar", "Stock panel retained", t) }
    }

    private fun watchClockPluginAddition(clockRoot: android.view.View) {
        val vto = clockRoot.viewTreeObserver
        if (!vto.isAlive) return
        val listener = object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (hookedClockLoaders.isNotEmpty() || discoverClockPluginInSubtree(clockRoot)) {
                    runCatching {
                        val currentVto = clockRoot.viewTreeObserver
                        if (currentVto.isAlive) currentVto.removeOnGlobalLayoutListener(this)
                    }
                    invalidateClockSubtree(clockRoot)
                }
            }
        }
        vto.addOnGlobalLayoutListener(listener)
    }

    private fun invalidateClockSubtree(view: android.view.View, depth: Int = 0) {
        if (depth > 10) return
        if (view.javaClass.name == "com.oplus.keyguard.clock.digital.widget.MyCustomizedTextView") {
            view.invalidate()
            return
        }
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                invalidateClockSubtree(view.getChildAt(i), depth + 1)
            }
        }
    }

    private fun discoverClockPluginInSubtree(view: android.view.View, depth: Int = 0): Boolean {
        if (depth > 10) return false
        if (view.javaClass.name.startsWith("com.oplus.keyguard.clock.digital.")) {
            installClockPluginHooks(view.javaClass.classLoader)
            return true
        }
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                if (discoverClockPluginInSubtree(view.getChildAt(i), depth + 1)) return true
            }
        }
        return false
    }

    private fun discoverPluginClassLoaderInSubtree(view: android.view.View, depth: Int = 0) {
        if (depth > 14) return
        val name = view.javaClass.name
        if (name.startsWith("com.oplus.systemui.plugins.")) {
            installSystemUiPluginHooks(view.javaClass.classLoader)
            if (NativeSystemUiGlass.shouldHideFluidCloudStroke(view.context)) {
                if (name == "com.oplus.systemui.plugins.shared.template.page.view.PageBackgroundView") {
                    runCatching { Reflect.call(view, "setMultiLightParams", emptyList<Any>()) }
                } else if (name == "com.oplus.systemui.plugins.seedling.card.ui.view.CardGradientOverlayView") {
                    view.visibility = android.view.View.GONE
                    view.background = null
                }
            }
        }
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                discoverPluginClassLoaderInSubtree(view.getChildAt(i), depth + 1)
            }
        }
    }

    private fun attachSeekBarsInSubtree(view: android.view.View, settings: PanelSettings) {
        if (view.javaClass.name == "com.oplus.systemui.volume.OplusVolumeSeekBar") {
            NativeVolumeSurface.bindSlider(view, settings.liquidGlassMaterial, settings)
            return
        }
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                attachSeekBarsInSubtree(view.getChildAt(i), settings)
            }
        }
    }

    private fun installAccessoryHostsHook(view: Class<*>) {
        runCatching {
            val loader = view.classLoader
            // R8 merged the host into a different synthetic class in the newer ROM.
            val hosts = sequenceOf("\$blurHostHelper\$1", "\$initODICaptionsH\$1").firstNotNullOfOrNull { suffix ->
                runCatching {
                    val type = Class.forName(view.name + suffix, false, loader)
                    val owner = type.getDeclaredField("this\$0").apply { isAccessible = true }
                    val method = type.getDeclaredMethod("sideAccessoryHosts")
                    check(owner.type == view && List::class.java.isAssignableFrom(method.returnType))
                    method to owner
                }.getOrNull()
            } ?: error("Native side accessory host contract missing")
            val (method, owner) = hosts
            hook(method).intercept { chain ->
                @Suppress("UNCHECKED_CAST")
                val stock = chain.proceed() as List<android.view.View>
                runCatching {
                    NativeActions.materialHosts(owner.get(chain.thisObject)!!, stock)
                }.onFailure { ModuleDebugLog.e("GlassSoundbar", "Side accessory material hosts failed", it) }
                    .getOrDefault(stock)
            }
        }.onFailure { hookLog(Log.WARN, "GlassSoundbar", "Side accessory material host hook unavailable", it) }
    }
}
