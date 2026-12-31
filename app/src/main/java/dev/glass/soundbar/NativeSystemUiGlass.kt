package dev.glass.soundbar

import com.mi.onextbox.lsp.controlcentre.GridViews
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.SurfaceControl
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.IdentityHashMap
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

internal object NotificationFeatureRouting {
    fun useHeadsUpRowFlag(inStack: Boolean, mode: String?): Boolean =
        !inStack || mode?.startsWith("SHADE_") != true

    // The row can already be on the keyguard while the shared stack still reports SHADE.
    fun onKeyguard(row: Boolean?, stack: Int?, tracked: Int?, blurMode: String?): Boolean {
        if (row == true) return true
        val state = stack ?: tracked
        if (state != null) return state == 1
        return row ?: (blurMode == "WALLPAPER_A" || blurMode == "WALLPAPER_B")
    }

    fun resolveNotificationFeature(isHeadsUp: Boolean, onKeyguard: Boolean): LiquidGlassFeature = when {
        isHeadsUp -> LiquidGlassFeature.HEADS_UP
        onKeyguard -> LiquidGlassFeature.LOCKSCREEN
        else -> LiquidGlassFeature.NOTIFICATION
    }

    fun isFeatureEnabled(settings: PanelSettings, feature: LiquidGlassFeature): Boolean = when (feature) {
        LiquidGlassFeature.HEADS_UP -> settings.headsUpLiquidGlass
        LiquidGlassFeature.LOCKSCREEN -> settings.lockscreenLiquidGlass
        LiquidGlassFeature.NOTIFICATION -> settings.notificationLiquidGlass
        LiquidGlassFeature.FLUID_CLOUD -> settings.fluidCloudLiquidGlass
        LiquidGlassFeature.CONTROL_CENTER -> settings.controlCenterLiquidGlass
        LiquidGlassFeature.VOLUME_PANEL -> settings.liquidGlassMaterial
        LiquidGlassFeature.LAUNCHER -> settings.launcherLiquidGlass
        LiquidGlassFeature.RECENTS -> settings.recentsLiquidGlass
    }
}

internal enum class ControlCenterGlassSurface {
    TILES_AND_PANELS,
    TOP_BUTTON,
    SLIDER_OR_DEVICE,
    SECONDARY_PAGE,
}

internal object ControlCenterGlassRouting {
    fun classify(ancestorClassNames: List<String>): ControlCenterGlassSurface {
        if (ancestorClassNames.any { name ->
                name.contains("ViewDialog") ||
                    name.contains("QSDetail") ||
                    name.contains("QsDetail") ||
                    name.contains("DetailDialog") ||
                    name.contains("SystemUiDialog") ||
                    name.contains("MediaDetail") ||
                    name.startsWith("com.oplus.systemui.viewdialog.") ||
                    name.startsWith("com.oplus.systemui.common.dialog.")
            }
        ) {
            return ControlCenterGlassSurface.SECONDARY_PAGE
        }
        val hasHeaderOrFooter = ancestorClassNames.any {
            it.contains("Header") || it.contains("Footer") || it.contains("QuickEntrance")
        }
        if (ancestorClassNames.any { name ->
                name.contains("OplusQuickStatusBarHeader") ||
                    name.contains("OplusQSFooter") ||
                    name.contains("OplusQsFooterSettings") ||
                    name.contains("QuickEntrance") ||
                    name.contains("MoreButton") ||
                    name.contains("EditButton") ||
                    name.contains("SettingButton") ||
                    (name.contains("SpotLightImageButton") && hasHeaderOrFooter)
            }
        ) {
            return ControlCenterGlassSurface.TOP_BUTTON
        }
        if (ancestorClassNames.any { name ->
                name.contains("SeekBar") ||
                    name.contains("Slider") ||
                    name.contains("MyDevice") ||
                    name.contains("DeviceControl") ||
                    name.contains("Brightness") ||
                    name.contains("OplusQsVolume")
            }
        ) {
            return ControlCenterGlassSurface.SLIDER_OR_DEVICE
        }
        return ControlCenterGlassSurface.TILES_AND_PANELS
    }

    fun isEnabled(settings: PanelSettings, surface: ControlCenterGlassSurface): Boolean {
        if (!settings.enabled || !settings.controlCenterLiquidGlass) return false
        return when (surface) {
            ControlCenterGlassSurface.TILES_AND_PANELS -> true
            ControlCenterGlassSurface.TOP_BUTTON -> settings.controlCenterTopButtonsGlass
            ControlCenterGlassSurface.SLIDER_OR_DEVICE -> settings.controlCenterSlidersAndDevicesGlass
            ControlCenterGlassSurface.SECONDARY_PAGE -> settings.controlCenterSecondaryPagesGlass
        }
    }
}

/**
 * Extends NativeLiquidGlass (iOS 26 / iOS 27 AGSL shader) to ColorOS 17
 * SystemUI Control Center (QS tiles, sliders, media cards, detail sheets),
 * System Notifications (shade, lockscreen, heads-up cards), and the
 * full-screen shade/Control Center backdrop overlay & blur (ScrimView).
 */
internal object NativeSystemUiGlass {
    private enum class AutoBlurKind {
        NONE,
        CONTROL_CENTER,
        NOTIFICATION_CONTROL,
        LOCKSCREEN_CAPSULE,
        SCRIM_BACKDROP,
    }

    private class AutoBlurEntry(
        val kind: AutoBlurKind,
        val host: WeakReference<View>?,
        val proxy: Any?,
        val config: Any?,
        val role: LiquidGlassSurfaceRole,
        var lastSettings: PanelSettings? = null,
        var lastFeature: LiquidGlassFeature? = null,
    )

    private class NotificationEntry(
        val host: WeakReference<View>,
        val proxy: Any,
        val extRef: WeakReference<Any>? = null,
        var lastSettings: PanelSettings? = null,
        var isHeadsUp: Boolean = false,
        var lastFeature: LiquidGlassFeature? = null,
    )

    /** Enough steps for a smooth fade, and still a nearly sharp picture. */
    private const val MIN_SCRIM_RADIUS = 24

    private class ScrimState(
        var original: NativeSurfacePreset,
        var lastTone: Float = 0f,
        var lastOpacity: Float = PanelSettings.DEFAULT_TINT_OPACITY,
        var lastBlurScale: Float = PanelSettings.DEFAULT_TINT_OPACITY,
        var modified: Boolean = false,
    )

    private class CapsuleEarState(
        val host: WeakReference<View>,
        val proxy: Any,
        val config: Any,
        val stroke: Any?,
        val optics: Any?,
        val innerShadow: Any?,
        var stripped: Boolean = false,
    )

    private class AffordanceBlurEntry(
        val host: WeakReference<View>?,
        val scope: LiquidGlassScope = LiquidGlassScope.LOCKSCREEN,
        val role: LiquidGlassSurfaceRole = LiquidGlassSurfaceRole.BUTTON,
        var lastSettings: PanelSettings? = null,
        var lastFeature: LiquidGlassFeature? = null,
    )

    private val autoBlurCache = WeakHashMap<Drawable, AutoBlurEntry>()
    private val notificationMap = WeakHashMap<Drawable, NotificationEntry>()
    private val platformControlCache = WeakHashMap<Drawable, AutoBlurEntry>()
    private val lockscreenCapsuleCache = WeakHashMap<Drawable, AutoBlurEntry>()
    private val capsuleEarMap = WeakHashMap<Drawable, CapsuleEarState>()
    private val affordanceBlurCache = WeakHashMap<Drawable, AffordanceBlurEntry>()
    private val fluidCardBlurs = WeakHashMap<View, Drawable>()
    private val fluidCardStockBackgrounds = WeakHashMap<View, Drawable?>()
    private val fluidCardViewRootManagers = WeakHashMap<View, WeakReference<Any>>()
    private val fluidTopGradientPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fluidTopGradientRect = RectF()
    private var fluidTopGradientTop = Float.NaN
    private var fluidTopGradientBottom = Float.NaN
    private val fluidTopGradientColors = intArrayOf(
        Color.argb(176, 0, 0, 0),
        Color.argb(156, 0, 0, 0),
        Color.argb(84, 0, 0, 0),
        Color.TRANSPARENT,
    )
    private val fluidTopGradientStops = floatArrayOf(0f, 0.30f, 0.68f, 1f)
    private class FloatingBlurHost(
        val listener: View.OnAttachStateChangeListener,
        val isHeadsUp: Boolean,
        val registeredAtMs: Long,
        var everShown: Boolean,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val floatingBlurHosts = WeakHashMap<View, FloatingBlurHost>()
    @Volatile private var platformBlurManagerRef: WeakReference<Any>? = null
    @Volatile private var lastFloatingSurfaceRef: WeakReference<SurfaceControl>? = null
    @Volatile private var lastFloatingCaptureUptimeMs: Long = 0L
    @Volatile private var floatingBlurActive: Boolean = false
    @Volatile private var blurPauseMethod: Method? = null
    @Volatile private var blurResumeMethod: Method? = null
    @Volatile private var blurSetFreqMethod: Method? = null
    @Volatile private var blurGetFreqMethod: Method? = null
    @Volatile private var blurUpdateCaptureMethod: Method? = null
    @Volatile private var blurMethodsResolvedFor: ClassLoader? = null

    private val savedExcludeRules = WeakHashMap<Any, Any>()
    @Volatile private var systemUiClassLoader: ClassLoader? = null
    @Volatile private var appContextRef: WeakReference<Context>? = null
    @Volatile var onPluginClassLoaderDiscovered: ((ClassLoader) -> Unit)? = null

    fun initClassLoader(loader: ClassLoader?) {
        if (loader != null) systemUiClassLoader = loader
    }

    private fun resolveSystemUiAppContext(fallback: Context? = null): Context? {
        appContextRef?.get()?.let { return it }
        runCatching {
            val activityThread = Class.forName("android.app.ActivityThread")
            (activityThread.getDeclaredMethod("currentApplication").invoke(null) as? Context)?.also {
                appContextRef = WeakReference(it)
            }
        }.getOrNull()?.let { return it }
        platformBlurManagerRef?.get()?.let { mgr ->
            runCatching { (Reflect.call(mgr, "getContext") as? Context)?.applicationContext }.getOrNull()?.let {
                appContextRef = WeakReference(it)
                return it
            }
        }
        scrimBehindViewRef?.get()?.context?.applicationContext?.let {
            appContextRef = WeakReference(it)
            return it
        }
        return fallback?.applicationContext ?: fallback
    }

    fun capturePlatformBlurManager(manager: Any?) {
        if (manager != null) {
            platformBlurManagerRef = WeakReference(manager)
        }
    }

    private fun resolvePlatformBlurManager(): Any? {
        platformBlurManagerRef?.get()?.let { return it }
        val loader = systemUiClassLoader ?: return null
        return runCatching {
            val vbmClass = Class.forName(
                "com.oplus.systemui.volume.utils.material.VolumeBlurManager",
                false,
                loader,
            )
            val method = vbmClass.getDeclaredMethod("platformBlurManagerOrNull").apply { isAccessible = true }
            method.invoke(null)?.also { platformBlurManagerRef = WeakReference(it) }
        }.getOrNull()
    }

    private fun ensureBlurStaticMethods(): Boolean {
        val loader = systemUiClassLoader ?: return false
        if (blurMethodsResolvedFor === loader && blurResumeMethod != null) return true
        return runCatching {
            val blurClass = Class.forName("com.oplus.posteffect.Blur", false, loader)
            blurPauseMethod = blurClass.getDeclaredMethod("pauseWindowBlur", Context::class.java).apply { isAccessible = true }
            blurResumeMethod = blurClass.getDeclaredMethod("resumeWindowBlur", Context::class.java).apply { isAccessible = true }
            blurSetFreqMethod = blurClass.getDeclaredMethod(
                "setBlurFrequency",
                Context::class.java,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            blurGetFreqMethod = blurClass.getDeclaredMethod("getBlurFrequency", Context::class.java).apply { isAccessible = true }
            blurUpdateCaptureMethod = blurClass.getDeclaredMethod(
                "updateCapture",
                Context::class.java,
                SurfaceControl::class.java,
            ).apply { isAccessible = true }
            blurMethodsResolvedFor = loader
            true
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Failed to resolve posteffect Blur static methods", it) }
            .getOrDefault(false)
    }

    private fun resolveTargetBlurFrequency(manager: Any?, appContext: Context): Int {
        val fpsMode = GlassBlurFps.fromFps(PanelSettings.read(appContext).glassBlurFps)
        val loader = systemUiClassLoader
        if (loader != null) {
            val enumName = when (fpsMode) {
                GlassBlurFps.STATIC -> "STATIC"
                GlassBlurFps.FPS_30 -> "MOTION"
                GlassBlurFps.FPS_60 -> "MOTION_60"
                GlassBlurFps.FPS_120 -> "MOTION_120"
            }
            val resolved = runCatching {
                val modeClass = Class.forName(
                    "com.android.systemui.panelanimation.platformblur.PlatformBlurManager\$PlatformBlurMode",
                    false,
                    loader,
                )
                val constant = modeClass.getField(enumName).get(null) ?: return@runCatching fpsMode.postEffectFrequency
                val freq = if (manager != null) {
                    runCatching { Reflect.call(constant, "getBlurFrequency", manager) as? Int }.getOrNull()
                } else null
                freq ?: (Reflect.fieldOrNull(constant, "blurFrequency") as? Int) ?: fpsMode.postEffectFrequency
            }.getOrDefault(fpsMode.postEffectFrequency)
            return resolved
        }
        return fpsMode.postEffectFrequency
    }

    fun shouldOverrideGlobalBlurFrequency(manager: Any? = null): Boolean {
        val mgr = manager?.also(::capturePlatformBlurManager) ?: resolvePlatformBlurManager()
        val appContext = resolveSystemUiAppContext(
            mgr?.let { runCatching { Reflect.call(it, "getContext") as? Context }.getOrNull() },
        ) ?: return false
        val settings = PanelSettings.read(appContext)
        if (!settings.enabled) return false
        val anyGlassEnabled = settings.liquidGlassMaterial ||
            settings.notificationLiquidGlass ||
            settings.controlCenterLiquidGlass ||
            settings.headsUpLiquidGlass ||
            settings.fluidCloudLiquidGlass ||
            settings.lockscreenLiquidGlass
        return anyGlassEnabled && settings.glassBlurFps != 60
    }

    private fun resolveSurfaceControl(view: View?): SurfaceControl? {
        if (view == null || !view.isAttachedToWindow) return null
        return runCatching {
            val viewRootImpl = Reflect.call(view, "getViewRootImpl") ?: return@runCatching null
            (Reflect.call(viewRootImpl, "getSurfaceControl") as? SurfaceControl)?.takeIf { it.isValid }
        }.getOrNull()
    }

    private fun isFloatingHostDead(host: View, entry: FloatingBlurHost, nowMs: Long): Boolean {
        val visibleNow = host.isAttachedToWindow && host.isShown && host.windowVisibility == View.VISIBLE
        if (visibleNow) {
            entry.everShown = true
        }
        if (entry.everShown) {
            if (!visibleNow) return true
            if (entry.isHeadsUp && !isHeadsUpNotificationHost(host)) return true
            return false
        }
        return (nowMs - entry.registeredAtMs) > 1500L && !visibleNow
    }

    fun hasActiveFloatingPlatformBlur(): Boolean {
        val shouldScheduleRelease: Boolean
        val active: Boolean
        val nowMs = SystemClock.uptimeMillis()
        synchronized(floatingBlurHosts) {
            val iter = floatingBlurHosts.entries.iterator()
            while (iter.hasNext()) {
                val (host, entry) = iter.next()
                if (isFloatingHostDead(host, entry, nowMs)) {
                    runCatching { host.removeOnAttachStateChangeListener(entry.listener) }
                    iter.remove()
                }
            }
            active = floatingBlurHosts.isNotEmpty()
            shouldScheduleRelease = !active && floatingBlurActive
            if (shouldScheduleRelease) {
                floatingBlurActive = false
                lastFloatingSurfaceRef = null
            }
        }
        if (shouldScheduleRelease) {
            scheduleReleaseFloatingBlur()
        }
        return active
    }

    private fun isFloatingHostRegistered(host: View): Boolean = synchronized(floatingBlurHosts) {
        floatingBlurHosts.containsKey(host)
    }

    private fun registerFloatingBlurHost(host: View, surfaceControl: SurfaceControl?, isHeadsUp: Boolean) {
        val wasEmpty: Boolean
        val visibleNow = host.isAttachedToWindow && host.isShown && host.windowVisibility == View.VISIBLE
        synchronized(floatingBlurHosts) {
            wasEmpty = floatingBlurHosts.isEmpty()
            val existing = floatingBlurHosts[host]
            if (existing == null) {
                val listener = object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        synchronized(floatingBlurHosts) {
                            floatingBlurHosts[v]?.everShown =
                                v.isAttachedToWindow && v.isShown && v.windowVisibility == View.VISIBLE
                        }
                        val surf = resolveSurfaceControl(v)
                        if (surf != null) {
                            ensureFloatingBlurResumed(context = v.context, surfaceControl = surf, forceRestart = true)
                        }
                    }

                    override fun onViewDetachedFromWindow(v: View) {
                        unregisterFloatingBlurHost(v)
                    }
                }
                host.addOnAttachStateChangeListener(listener)
                floatingBlurHosts[host] = FloatingBlurHost(
                    listener = listener,
                    isHeadsUp = isHeadsUp,
                    registeredAtMs = SystemClock.uptimeMillis(),
                    everShown = visibleNow,
                )
            } else if (visibleNow) {
                existing.everShown = true
            }
            floatingBlurActive = true
        }
        val resolvedSurface = surfaceControl?.takeIf { it.isValid } ?: resolveSurfaceControl(host)
        val surfaceChanged = resolvedSurface != null && lastFloatingSurfaceRef?.get() !== resolvedSurface
        if (resolvedSurface != null) {
            lastFloatingSurfaceRef = WeakReference(resolvedSurface)
        }
        ensureFloatingBlurResumed(
            manager = null,
            context = host.context,
            surfaceControl = resolvedSurface,
            forceRestart = wasEmpty || surfaceChanged,
        )
    }

    private fun unregisterFloatingBlurHost(host: View) {
        val shouldRelease: Boolean
        val nowMs = SystemClock.uptimeMillis()
        synchronized(floatingBlurHosts) {
            floatingBlurHosts.remove(host)?.let { removed ->
                runCatching { host.removeOnAttachStateChangeListener(removed.listener) }
            }
            val iter = floatingBlurHosts.entries.iterator()
            while (iter.hasNext()) {
                val (other, entry) = iter.next()
                if (isFloatingHostDead(other, entry, nowMs)) {
                    runCatching { other.removeOnAttachStateChangeListener(entry.listener) }
                    iter.remove()
                }
            }
            shouldRelease = floatingBlurActive && floatingBlurHosts.isEmpty()
            if (shouldRelease) {
                floatingBlurActive = false
                lastFloatingSurfaceRef = null
            }
        }
        if (shouldRelease) {
            scheduleReleaseFloatingBlur()
        }
    }

    private fun scheduleReleaseFloatingBlur() {
        mainHandler.post {
            if (hasActiveFloatingPlatformBlur()) return@post
            val manager = resolvePlatformBlurManager() ?: return@post
            val volumeActive = runCatching { Reflect.fieldOrNull(manager, "volumeBlurActive") == true }.getOrDefault(false)
            if (volumeActive) return@post
            runCatching {
                Reflect.call(manager, "updatePlatformBlurState", "floatingGlassReleased")
                Reflect.fieldOrNull(manager, "currentPlatformBlurMode")?.let { mode ->
                    Reflect.call(manager, "setPlatformBlurMode", mode)
                }
            }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Floating blur release restore failed", it) }
        }
    }

    fun ensureFloatingBlurResumed(
        manager: Any? = null,
        context: Context? = null,
        surfaceControl: SurfaceControl? = null,
        forceRestart: Boolean = false,
    ) {
        val mgr = manager?.also(::capturePlatformBlurManager) ?: resolvePlatformBlurManager()
        val appContext = resolveSystemUiAppContext(
            context ?: mgr?.let { runCatching { Reflect.call(it, "getContext") as? Context }.getOrNull() },
        ) ?: return
        if (!ensureBlurStaticMethods()) return
        val managerResumed = mgr?.let { runCatching { Reflect.fieldOrNull(it, "isBlurResumed") as? Boolean }.getOrNull() }
        if (forceRestart || managerResumed != true) {
            if (forceRestart) {
                runCatching { blurPauseMethod?.invoke(null, appContext) }
            }
            if (mgr != null) {
                runCatching { Reflect.set(mgr, "isBlurResumed", java.lang.Boolean.TRUE) }
            }
            runCatching { blurResumeMethod?.invoke(null, appContext) }
        }
        applyFloatingMotionFrequency(mgr, appContext)
        if (surfaceControl != null && surfaceControl.isValid) {
            updateFloatingCapture(appContext, surfaceControl, throttled = !forceRestart)
        }
    }

    fun applyFloatingMotionFrequency(manager: Any? = null, context: Context? = null) {
        val mgr = manager?.also(::capturePlatformBlurManager) ?: resolvePlatformBlurManager()
        val appContext = resolveSystemUiAppContext(
            context ?: mgr?.let { runCatching { Reflect.call(it, "getContext") as? Context }.getOrNull() },
        ) ?: return
        if (!ensureBlurStaticMethods()) return
        val targetFreq = resolveTargetBlurFrequency(mgr, appContext)
        val currentFreq = runCatching { blurGetFreqMethod?.invoke(null, appContext) as? Int }.getOrNull()
        if (currentFreq != targetFreq) {
            runCatching { blurSetFreqMethod?.invoke(null, appContext, targetFreq) }
        }
    }

    private fun updateFloatingCapture(context: Context, surfaceControl: SurfaceControl, throttled: Boolean) {
        if (!surfaceControl.isValid) return
        if (throttled) {
            val now = SystemClock.uptimeMillis()
            if (now - lastFloatingCaptureUptimeMs < 16L) return
            lastFloatingCaptureUptimeMs = now
        } else {
            lastFloatingCaptureUptimeMs = SystemClock.uptimeMillis()
        }
        if (!ensureBlurStaticMethods()) return
        val appContext = resolveSystemUiAppContext(context) ?: return
        runCatching { blurUpdateCaptureMethod?.invoke(null, appContext, surfaceControl) }
    }

    private fun checkPluginClassLoader(view: View?) {
        val cb = onPluginClassLoaderDiscovered ?: return
        var cur: Any? = view
        var depth = 0
        var customRow: ViewGroup? = null
        while (cur is View && depth < 6) {
            val name = cur.javaClass.name
            if (name.startsWith("com.oplus.systemui.plugins.")) {
                cur.javaClass.classLoader?.let(cb)
                return
            }
            if (customRow == null && cur is ViewGroup && name.contains("OplusCustomRow")) {
                customRow = cur
            }
            cur = cur.parent
            depth++
        }
        customRow?.let { findPluginClassLoaderDown(it, cb, 0) }
    }

    private fun findPluginClassLoaderDown(view: View, cb: (ClassLoader) -> Unit, depth: Int): Boolean {
        if (depth > 6) return false
        if (view.javaClass.name.startsWith("com.oplus.systemui.plugins.")) {
            view.javaClass.classLoader?.let(cb)
            return true
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (findPluginClassLoaderDown(view.getChildAt(i), cb, depth + 1)) return true
            }
        }
        return false
    }
    private const val OFF_SCREEN_MARGIN_DP = 96f

    // BlurConfig is a mutable data class: always key by identity.
    private val scrimStates = IdentityHashMap<Any, ScrimState>()
    private val drawingNotification = ThreadLocal<Boolean>()

    private val scrimBackdropNode = RenderNode("SoundbarScrimBackdrop").apply {
        // Force a real offscreen GPU texture so replaying scrimBackdropNode inside each
        // tile/notification RenderNode samples exact rasterized pixels instead of re-running
        // BlurDrawable in a shifted coordinate space.
        setUseCompositingLayer(true, null)
    }
    private val frontScrimBackdropNode = RenderNode("SoundbarFrontScrimBackdrop").apply {
        setUseCompositingLayer(true, null)
    }
    private var scrimBehindViewRef: WeakReference<View>? = null
    private var scrimFrontViewRef: WeakReference<View>? = null
    @Volatile private var scrimBaseDrawableRef: WeakReference<Any>? = null
    @Volatile private var frontScrimBaseDrawableRef: WeakReference<Any>? = null
    private var lastScrimDrawableRef: WeakReference<Drawable>? = null
    private var lastFrontScrimDrawableRef: WeakReference<Drawable>? = null
    private val scrimSurfaceLoc = IntArray(2)
    @Volatile private var scrimSurfaceRect: Rect? = null
    @Volatile private var frontScrimSurfaceRect: Rect? = null
    private val hostToGlobal = Matrix()
    private val globalToHost = Matrix()
    private val scrimToGlobal = Matrix()
    private val scrimToBounds = Matrix()
    private val trackerMatrix = Matrix()
    private val trackerValues = FloatArray(9)
    @Volatile private var scrimBackdropReady = false
    @Volatile private var scrimBlurAmount = 0f
    @Volatile private var frontScrimBackdropReady = false
    @Volatile private var frontScrimBlurAmount = 0f

    private class MotionTracker(
        val hostRef: WeakReference<View>,
        val drawableRef: WeakReference<Drawable>,
        var vto: ViewTreeObserver,
        var lastTx: Float = Float.NaN,
        var lastTy: Float = Float.NaN,
        var lastSx: Float = Float.NaN,
        var lastSy: Float = Float.NaN,
        /** Went off screen without being drawn, so it has to be drawn again as soon as it comes back. */
        var skipped: Boolean = false,
    ) : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            val host = hostRef.get() ?: return true
            val drawable = drawableRef.get() ?: return true
            if (notificationMap[drawable]?.isHeadsUp == true) NativeLiquidGlass.refreshBannerLabel(drawable, host)
            val behindActive = scrimBackdropReady && scrimBlurAmount > 0.001f
            val frontActive = frontScrimBackdropReady && frontScrimBlurAmount > 0.001f
            val active = behindActive || frontActive
            if (!active && !skipped) return true
            if (!host.isAttachedToWindow || !host.isShown || !NativeLiquidGlass.isAttached(drawable)) return true
            trackerMatrix.reset()
            host.transformMatrixToGlobal(trackerMatrix)
            trackerMatrix.getValues(trackerValues)
            val tx = trackerValues[Matrix.MTRANS_X]
            val ty = trackerValues[Matrix.MTRANS_Y]
            val sx = trackerValues[Matrix.MSCALE_X]
            val sy = trackerValues[Matrix.MSCALE_Y]
            if (skipped || tx != lastTx || ty != lastTy || sx != lastSx || sy != lastSy) {
                // A page that slid out of the window moves along with the visible one. Nobody sees its glass.
                skipped = active && isOffScreen(host)
                if (skipped) {
                    logFirstSkip(host)
                    return true
                }
                lastTx = tx
                lastTy = ty
                lastSx = sx
                lastSy = sy
                drawable.invalidateSelf()
                host.invalidate()
            }
            return true
        }
    }

    private val motionTrackers = WeakHashMap<Drawable, MotionTracker>()
    private val screenMatrix = Matrix()
    private val hostArea = android.graphics.RectF()
    private val windowArea = android.graphics.RectF()

    /**
     * Whether [host] lies outside its window, with room to spare for a view that moves after the check. The whole
     * view counts, not one drawable: a grid slider's track and fill must be drawn or skipped together.
     */
    private fun isOffScreen(host: View): Boolean {
        val root = host.rootView ?: return false
        if (root === host || root.width <= 0 || root.height <= 0) return false
        screenMatrix.reset()
        host.transformMatrixToGlobal(screenMatrix)
        hostArea.set(0f, 0f, host.width.toFloat(), host.height.toFloat())
        screenMatrix.mapRect(hostArea)
        screenMatrix.reset()
        root.transformMatrixToGlobal(screenMatrix)
        windowArea.set(0f, 0f, root.width.toFloat(), root.height.toFloat())
        screenMatrix.mapRect(windowArea)
        val margin = OFF_SCREEN_MARGIN_DP * host.resources.displayMetrics.density
        return hostArea.right < windowArea.left - margin || hostArea.left > windowArea.right + margin ||
            hostArea.bottom < windowArea.top - margin || hostArea.top > windowArea.bottom + margin
    }

    private var skipLogged = false

    private fun logFirstSkip(host: View) {
        if (skipLogged) return
        skipLogged = true
        ModuleDebugLog.i("GlassSoundbar", "Off-screen glass is not drawn: first ${host.width}x${host.height} ${host.javaClass.simpleName}")
    }

    /**
     * True when a shade surface needs no drawing because it is off screen. Only for surfaces with a live motion
     * tracker, which draws them again when they come back.
     */
    fun skipsOffScreen(drawable: Drawable, host: View): Boolean {
        if (!isShadeBackdropShown()) return false
        val tracker = motionTrackers[drawable] ?: return false
        if (tracker.hostRef.get() !== host || !tracker.vto.isAlive || !isOffScreen(host)) return false
        tracker.skipped = true
        logFirstSkip(host)
        return true
    }

    private fun ensureMotionTracker(host: View, drawable: Drawable) {
        val existing = motionTrackers[drawable]
        if (existing != null && existing.hostRef.get() === host && existing.vto.isAlive) return
        removeMotionTracker(drawable)
        val vto = host.viewTreeObserver
        if (!vto.isAlive) return
        val tracker = MotionTracker(WeakReference(host), WeakReference(drawable), vto)
        vto.addOnPreDrawListener(tracker)
        motionTrackers[drawable] = tracker
    }

    private fun removeMotionTracker(drawable: Drawable) {
        motionTrackers.remove(drawable)?.let { tracker ->
            runCatching {
                if (tracker.vto.isAlive) tracker.vto.removeOnPreDrawListener(tracker)
            }
        }
    }

    @Volatile
    private var currentStatusBarState: Int? = null

    fun onStatusBarStateChanged(state: Int) {
        if (currentStatusBarState == state) return
        currentStatusBarState = state
        notificationMap.values.forEach { it.host.get()?.postInvalidateOnAnimation() }
        platformControlCache.values.forEach { it.host?.get()?.postInvalidateOnAnimation() }
    }

    internal fun resolveNotificationFeature(isHeadsUp: Boolean, onKeyguard: Boolean): LiquidGlassFeature =
        NotificationFeatureRouting.resolveNotificationFeature(isHeadsUp, onKeyguard)

    internal fun isFeatureEnabled(settings: PanelSettings, feature: LiquidGlassFeature): Boolean =
        NotificationFeatureRouting.isFeatureEnabled(settings, feature)

    private fun isLockscreenNotificationHost(host: View, ext: Any? = null): Boolean {
        var cur: View? = host
        var row: Boolean? = null
        var stack: Int? = null
        while (cur != null) {
            val view = cur
            val name = view.javaClass.simpleName
            if (name == "ExpandableNotificationRow" || name == "NotificationBackgroundView") {
                row = runCatching { Reflect.fieldOrNull(view, "mOnKeyguard") as? Boolean }.getOrNull() ?: row
                if (row == true) return true
            }
            if (name == "NotificationStackScrollLayout") {
                stack = runCatching { Reflect.fieldOrNull(view, "mStatusBarState") as? Int }.getOrNull()
                break
            }
            cur = view.parent as? View
        }
        if (ext != null && row == null) {
            row = runCatching {
                val entry = Reflect.fieldOrNull(ext, "entry") ?: return@runCatching null
                val owner = Reflect.call(entry, "getRow") ?: return@runCatching null
                Reflect.fieldOrNull(owner, "mOnKeyguard") as? Boolean
            }.getOrNull()
        }
        val tracked = currentStatusBarState
        val mode = if (ext != null && row == null && stack == null && tracked == null) {
            runCatching { Reflect.fieldOrNull(ext, "notificationBlurMode")?.toString() }.getOrNull()
        } else null
        return NotificationFeatureRouting.onKeyguard(row, stack, tracked, mode)
    }

    private fun resolveNotificationFeature(host: View, ext: Any? = null): LiquidGlassFeature =
        resolveNotificationFeature(
            isHeadsUp = isHeadsUpNotificationHost(host, ext),
            onKeyguard = isLockscreenNotificationHost(host, ext),
        )

    private fun isNotificationOverlayHost(host: View): Boolean {
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 3) {
            if (cur.javaClass.name.contains("NotificationOverlayBackgroundView")) return true
            cur = cur.parent
            depth++
        }
        return false
    }

    fun shouldSuppressStackedMask(ext: Any): Boolean {
        val bgView = runCatching { Reflect.call(ext, "getBgView") as? View }.getOrNull() ?: return false
        val settings = PanelSettings.read(bgView.context)
        if (!settings.enabled) return false
        return isFeatureEnabled(settings, resolveNotificationFeature(bgView, ext))
    }

    fun shouldSuppressStackedControl(control: Any): Boolean {
        val bgView = runCatching { Reflect.call(control, "getBackgroundView") as? View }.getOrNull() ?: return false
        val ext = runCatching { Reflect.call(bgView, "getExt") }.getOrNull()
        val settings = PanelSettings.read(bgView.context)
        if (!settings.enabled) return false
        return isFeatureEnabled(settings, resolveNotificationFeature(bgView, ext))
    }

    @Volatile
    private var mediaCoverColorArgb: Int = 0

    private fun resolveContext(context: Context?): Context? {
        if (context != null) return context
        scrimBehindViewRef?.get()?.context?.let { return it }
        appContextRef?.get()?.let { return it }
        return runCatching {
            val activityThread = Class.forName("android.app.ActivityThread")
            (activityThread.getDeclaredMethod("currentApplication").invoke(null) as? Context)?.also {
                appContextRef = WeakReference(it)
            }
        }.getOrNull()
    }

    fun shouldHideControlCenterStroke(context: Context?): Boolean {
        val ctx = resolveContext(context) ?: return false
        val settings = PanelSettings.read(ctx)
        return settings.enabled && settings.controlCenterLiquidGlass
    }

    fun shouldHideLockscreenStroke(context: Context?): Boolean {
        val ctx = resolveContext(context) ?: return false
        val settings = PanelSettings.read(ctx)
        return settings.enabled && settings.lockscreenLiquidGlass
    }

    fun shouldHideFluidCloudStroke(context: Context?): Boolean {
        val ctx = resolveContext(context) ?: return false
        val settings = PanelSettings.read(ctx)
        return settings.enabled && settings.fluidCloudLiquidGlass
    }

    fun shouldHideNotificationStroke(context: Context?): Boolean {
        val ctx = resolveContext(context) ?: return false
        val settings = PanelSettings.read(ctx)
        return if (currentStatusBarState == 1) {
            settings.enabled && (settings.lockscreenLiquidGlass || settings.headsUpLiquidGlass)
        } else {
            settings.enabled && (settings.notificationLiquidGlass || settings.headsUpLiquidGlass)
        }
    }

    /** Whether a control center tile may show SystemUI's own press light on top of the engine's glass. */
    fun keepsStockPressLight(view: View?): Boolean = view != null &&
        PanelSettings.read(view.context).mochiGlassEngine && isControlCenterHost(view) &&
        GlassTouchEffects.showsStockLight(view)

    fun shouldHideStrokeForView(view: View?): Boolean {
        val ctx = resolveContext(view?.context) ?: return false
        val settings = PanelSettings.read(ctx)
        if (!settings.enabled) return false
        if (view == null) return shouldHideNotificationStroke(ctx)
        return when {
            isFluidCloudCardHost(view) -> settings.fluidCloudLiquidGlass
            isHeadsUpNotificationHost(view) || isFullScreenBannerHost(view) -> settings.headsUpLiquidGlass
            isControlCenterHost(view) -> isControlCenterSurfaceEnabled(settings, view)
            isLockscreenHost(view) || isLockscreenNotificationHost(view) -> settings.lockscreenLiquidGlass
            else -> settings.notificationLiquidGlass
        }
    }

    fun shouldUsePlatformBlurForHeadsUp(view: View?): Boolean {
        val ctx = resolveContext(view?.context) ?: return false
        val settings = PanelSettings.read(ctx)
        return settings.enabled && settings.headsUpLiquidGlass
    }

    private fun getInitializedPlatformBlurHelper(proxy: Any): Any? {
        val delegate = Reflect.fieldOrNull(proxy, "platformBlurHelper\$delegate") ?: return null
        val initialized = runCatching { Reflect.call(delegate, "isInitialized") == true }.getOrDefault(false)
        if (!initialized) return null
        return runCatching { Reflect.call(delegate, "getValue") }.getOrNull()
    }

    private fun bypassPlatformExcludeRules(proxy: Any, bypass: Boolean) {
        runCatching {
            val helper = getInitializedPlatformBlurHelper(proxy)
            if (bypass) {
                Reflect.fieldOrNull(proxy, "excludeRules")?.let { rule ->
                    savedExcludeRules.putIfAbsent(proxy, rule)
                    Reflect.set(proxy, "excludeRules", null)
                }
                if (helper != null) {
                    Reflect.fieldOrNull(helper, "excludeRules")?.let { rule ->
                        savedExcludeRules.putIfAbsent(helper, rule)
                        Reflect.set(helper, "excludeRules", null)
                    }
                }
            } else {
                savedExcludeRules.remove(proxy)?.let { rule ->
                    Reflect.set(proxy, "excludeRules", rule)
                }
                if (helper != null) {
                    savedExcludeRules.remove(helper)?.let { rule ->
                        Reflect.set(helper, "excludeRules", rule)
                    }
                }
            }
        }
    }

    private fun platformStaticBlurType(loader: ClassLoader?): Any? = runCatching {
        Class.forName(
            "com.oplusos.systemui.common.blurability.ViewBlurProxy\$BlurType\$BlurTypePlatformStatic",
            false,
            loader ?: systemUiClassLoader,
        ).getField("INSTANCE").get(null)
    }.getOrNull()

    fun ensureHeadsUpPlatformBlur(viewBlurManager: Any, view: View, isPinning: Boolean): Boolean {
        return runCatching {
            val proxy = Reflect.call(viewBlurManager, "getBlurProxyForView", view)
                ?: (Reflect.field(viewBlurManager, "viewBlurProxyes") as? Map<*, *>)?.get(view)
                ?: return@runCatching false
            if (isPinning) {
                runCatching { Reflect.set(viewBlurManager, "pinningBgView", view) }
            }
            // Resume live platform blur at 60Hz before PlatformBlurDrawable registers with
            // BlurDrawableManager so heads-up notifications sample dynamically instead of freezing.
            registerFloatingBlurHost(view, resolveSurfaceControl(view), isHeadsUp = true)
            // ViewBlurManager installs excludeRules = { headsUpWindow.isHeadsUpView(it) } on every
            // notification ViewBlurProxy, which causes PlatformBlurHelper.ensureBlurDrawable() to
            // silently skip creating PlatformBlurDrawable for heads-up notifications.
            bypassPlatformExcludeRules(proxy, bypass = true)
            val platformStaticType = platformStaticBlurType(proxy.javaClass.classLoader)
                ?: return@runCatching false
            runCatching {
                if (Reflect.call(proxy, "getBlurEnabled") != true) {
                    Reflect.call(proxy, "setBlurEnabled", true)
                }
            }
            Reflect.call(proxy, "setBlurType", platformStaticType)
            // setBlurType may have lazily initialized platformBlurHelper$delegate; clear its rule too.
            NativeLiquidGlass.trackBanner(proxy, viewBlurManager, true)
            bypassPlatformExcludeRules(proxy, bypass = true)
            syncPlatformBlurWindow(proxy, view)
            (Reflect.call(proxy, "getBlurDrawable", null) as? Drawable)?.let { drawable ->
                registerPlatformBlur(proxy, drawable)
            }
            view.post {
                if (view.isAttachedToWindow && isHeadsUpNotificationHost(view)) {
                    val liveSurface = resolveSurfaceControl(view)
                    registerFloatingBlurHost(view, liveSurface, isHeadsUp = true)
                    syncPlatformBlurWindow(proxy, view)
                }
            }
            true
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "HeadsUp platform blur switch failed", it) }
            .getOrDefault(false)
    }

    fun onHeadsUpBlurCancelled(viewBlurManager: Any, view: View) {
        unregisterFloatingBlurHost(view)
        runCatching {
            val proxy = Reflect.call(viewBlurManager, "getBlurProxyForView", view)
                ?: (Reflect.field(viewBlurManager, "viewBlurProxyes") as? Map<*, *>)?.get(view)
                ?: return@runCatching
            NativeLiquidGlass.trackBanner(proxy, null, false)
            bypassPlatformExcludeRules(proxy, bypass = false)
            syncPlatformBlurWindow(proxy, view)
        }
    }

    fun isFluidCardBlurActive(view: View): Boolean {
        val active = fluidCardBlurs[view] ?: return false
        return view.background === active && NativeLiquidGlass.isDirectBlurTarget(active)
    }

    fun syncFluidCardBlur(cardBgView: View, viewRootManager: Any? = null, gradientOverlayView: View? = null) {
        if (viewRootManager != null) {
            fluidCardViewRootManagers[cardBgView] = WeakReference(viewRootManager)
        }
        val settings = PanelSettings.read(cardBgView.context)
        if (!settings.enabled || !settings.fluidCloudLiquidGlass) {
            if (fluidCardBlurs.containsKey(cardBgView)) {
                detachFluidCardBlur(cardBgView, restoreStockBackground = true)
            }
            return
        }
        val active = fluidCardBlurs[cardBgView]
        if (active != null && cardBgView.background === active && NativeLiquidGlass.isDirectBlurTarget(active)) {
            val viewRootImpl = runCatching { Reflect.call(cardBgView, "getViewRootImpl") }.getOrNull()
            val currentSurface = runCatching { viewRootImpl?.let { Reflect.call(it, "getSurfaceControl") as? SurfaceControl } }.getOrNull()
            val activeSurface = runCatching { Reflect.call(active, "getSurfaceControl") as? SurfaceControl }.getOrNull()
            if (currentSurface != null && currentSurface.isValid && activeSurface === currentSurface) {
                if (!floatingBlurActive || !isFloatingHostRegistered(cardBgView)) {
                    registerFloatingBlurHost(cardBgView, currentSurface, isHeadsUp = false)
                }
                return
            }
        }
        attachFluidCardBlur(cardBgView, viewRootManager, gradientOverlayView)
    }

    fun attachFluidCardBlur(
        cardBgView: View,
        viewRootManager: Any? = null,
        gradientOverlayView: View? = null,
    ): Boolean {
        if (viewRootManager != null) {
            fluidCardViewRootManagers[cardBgView] = WeakReference(viewRootManager)
        }
        val settings = PanelSettings.read(cardBgView.context)
        if (!settings.enabled || !settings.fluidCloudLiquidGlass) {
            detachFluidCardBlur(cardBgView, restoreStockBackground = true)
            return false
        }
        return runCatching {
            val viewRootImpl = Reflect.call(cardBgView, "getViewRootImpl") ?: return@runCatching false
            val surfaceControl = Reflect.call(viewRootImpl, "getSurfaceControl") as? SurfaceControl
                ?: return@runCatching false
            if (!surfaceControl.isValid) return@runCatching false
            val loader = systemUiClassLoader ?: return@runCatching false
            // Fluid Cloud views come from SystemUIPlugin (PluginContextWrapper whose
            // applicationContext is null or non-host). BaseDrawable.<init> calls
            // context.getApplicationContext() and crashes with NPE unless given the real
            // com.android.systemui Application context.
            val systemUiApp = resolveSystemUiAppContext() ?: return@runCatching false
            if (systemUiApp.applicationContext == null) return@runCatching false

            val eff = settings.forFeature(LiquidGlassFeature.FLUID_CLOUD)
            val opticalParams = eff.effectiveOpticalParams(settings.glassStyle)
            // ContinuousBlurDrawable removes itself if blurRadius <= 0; clamp to [1, 80].
            val targetRadius = opticalParams.blurRadius

            // Build & configure BlurDrawable BEFORE clearing stock ViewRootManager blur so any
            // unexpected failure leaves stock material intact instead of a transparent card.
            val blurDrawableClass = Class.forName("com.oplus.posteffect.BlurDrawable", false, loader)
            val blurDrawable = runCatching {
                blurDrawableClass.getDeclaredConstructor(
                    Context::class.java,
                    SurfaceControl::class.java,
                ).apply { isAccessible = true }.newInstance(systemUiApp, surfaceControl) as Drawable
            }.getOrElse {
                val ctor4 = blurDrawableClass.declaredConstructors.first { c ->
                    c.parameterCount == 4 &&
                        c.parameterTypes[0] == SurfaceControl::class.java &&
                        c.parameterTypes[1] == Context::class.java &&
                        c.parameterTypes[2] == Boolean::class.javaPrimitiveType
                }.apply { isAccessible = true }
                ctor4.newInstance(surfaceControl, systemUiApp, true, null) as Drawable
            }
            val blurParamClass = Class.forName("com.oplus.posteffect.BlurParam", false, loader)
            // Match PlatformBlurDrawable.applyBlurConfig: BlurParam(0, 63) keeps blurType = 0
            // (standard background blur) with default BaseParam + empty BlendParam.
            val blurParam = blurParamClass.getDeclaredConstructor(
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }.newInstance(0, 63)
            Reflect.call(blurParam, "setBlurRadius", targetRadius)
            Reflect.call(blurDrawable, "setBlurParamsSync", blurParam)
            runCatching { Reflect.call(blurDrawable, "setPositionDrawThresholdPx", 4) }
            runCatching { Reflect.call(blurDrawable, "setPlaceHolderColor", 0) }
            runCatching { Reflect.call(blurDrawable, "setShaderBlendParams", ArrayList<Any>()) }
            runCatching { Reflect.call(blurDrawable, "setGradientStrokeLineParams", null) }
            runCatching { Reflect.call(blurDrawable, "setInnerShadowParams", null) }
            runCatching { Reflect.call(blurDrawable, "setOpticsParams", null) }
            runCatching { Reflect.call(blurDrawable, "setEnableBlurShader", false) }
            runCatching { Reflect.call(blurDrawable, "setEnableShader", false) }
            blurDrawable.alpha = 255

            if (!fluidCardStockBackgrounds.containsKey(cardBgView) && cardBgView.background !== fluidCardBlurs[cardBgView]) {
                fluidCardStockBackgrounds[cardBgView] = cardBgView.background
            }
            fluidCardStockBackgrounds[cardBgView]?.let { NativeLiquidGlass.rememberDirectColor(blurDrawable, it) }
            // Clear any previous SurfaceFlinger BackgroundBlurDrawable region on this ViewRootManager.
            val vrm = viewRootManager
                ?: fluidCardViewRootManagers[cardBgView]?.get()
                ?: Reflect.fieldOrNull(cardBgView, "d")
            if (vrm != null) {
                runCatching { Reflect.call(vrm, "setBlurRadius", 0) }
                runCatching {
                    (Reflect.call(vrm, "getBackgroundBlurDrawable") as? Drawable)?.setVisible(false, false)
                }
            }
            // Hide the native gradient stroke overlay sibling if present.
            val overlay = gradientOverlayView
                ?: runCatching { Reflect.call(cardBgView, "getGradientOverlayView") as? View }.getOrNull()
            if (overlay != null) {
                overlay.visibility = View.GONE
                overlay.background = null
            }
            detachFluidCardBlur(cardBgView)

            // Resume live platform blur at 60Hz BEFORE attaching blurDrawable to the view so
            // BlurDrawableManager does not append PauseBlur when this floating card registers.
            registerFloatingBlurHost(cardBgView, surfaceControl, isHeadsUp = false)

            val night = settings.isNight(cardBgView.context)
            val tone = if (night) settings.liquidPanelDarkTone else settings.liquidPanelTone
            NativeLiquidGlass.attachDirectBlur(
                host = cardBgView,
                drawable = blurDrawable,
                role = LiquidGlassSurfaceRole.PANEL,
                style = settings.glassStyle,
                tone = tone,
                highlightEnabled = true,
                tintEnabled = settings.shadeGlassWhiteVeil,
                dispersion = settings.dispersion,
                opacityScale = eff.glassOpacityScale(),
                opticalParams = opticalParams,
                scope = LiquidGlassScope.NOTIFICATION,
                radiusDp = settings.glassCornerRadiusDp,
            )
            affordanceBlurCache[blurDrawable] = AffordanceBlurEntry(
                host = WeakReference(cardBgView),
                scope = LiquidGlassScope.NOTIFICATION,
                role = LiquidGlassSurfaceRole.PANEL,
                lastSettings = settings,
            )
            fluidCardBlurs[cardBgView] = blurDrawable
            ensureMotionTracker(cardBgView, blurDrawable)
            cardBgView.outlineProvider = null
            cardBgView.clipToOutline = false
            cardBgView.background = blurDrawable
            cardBgView.invalidate()
            cardBgView.post {
                if (cardBgView.isAttachedToWindow && fluidCardBlurs[cardBgView] === blurDrawable) {
                    val liveSurface = resolveSurfaceControl(cardBgView) ?: surfaceControl
                    if (liveSurface.isValid) {
                        ensureFloatingBlurResumed(
                            context = systemUiApp,
                            surfaceControl = liveSurface,
                            forceRestart = false,
                        )
                        updateFloatingCapture(systemUiApp, liveSurface, throttled = false)
                    }
                    cardBgView.invalidate()
                }
            }
            true
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Fluid Cloud liquid glass attach failed", it) }
            .getOrDefault(false)
    }

    fun detachFluidCardBlur(cardBgView: View, restoreStockBackground: Boolean = false) {
        unregisterFloatingBlurHost(cardBgView)
        val old = fluidCardBlurs.remove(cardBgView) ?: return
        runCatching { Reflect.call(old, "removeBlurDrawable", false) }
        affordanceBlurCache.remove(old)
        removeMotionTracker(old)
        NativeLiquidGlass.detachDrawable(old)
        if (restoreStockBackground && cardBgView.background === old) {
            val stock = fluidCardStockBackgrounds.remove(cardBgView)
            cardBgView.background = stock
        } else if (!restoreStockBackground) {
            fluidCardStockBackgrounds.remove(cardBgView)
        }
    }

    private fun syncPlatformBlurWindow(proxy: Any, host: View) {
        if (!host.isAttachedToWindow) return
        runCatching {
            val viewRootImpl = Reflect.call(host, "getViewRootImpl") ?: return@runCatching
            val currentSurface = Reflect.call(viewRootImpl, "getSurfaceControl") as? SurfaceControl
                ?: return@runCatching
            if (!currentSurface.isValid) return@runCatching
            val helper = getInitializedPlatformBlurHelper(proxy) ?: return@runCatching
            val cachedDrawable = Reflect.fieldOrNull(helper, "blurDrawable") as? Drawable
            if (cachedDrawable == null) {
                Reflect.call(helper, "ensureBlurDrawable")
                if (Reflect.fieldOrNull(helper, "blurDrawable") != null) {
                    Reflect.call(proxy, "applyBlurConfig")
                    Reflect.fieldOrNull(proxy, "myCallback")?.let { cb ->
                        runCatching { Reflect.call(proxy, "setCallbackInner", cb) }
                    }
                }
                return@runCatching
            }
            val innerBlur = Reflect.call(cachedDrawable, "getBlurDrawable") ?: return@runCatching
            val cachedSurface = Reflect.call(innerBlur, "getSurfaceControl") as? SurfaceControl
            if (cachedSurface === currentSurface && cachedSurface.isValid) return@runCatching
            runCatching { Reflect.call(innerBlur, "removeBlurDrawable", false) }
            notificationMap.remove(cachedDrawable)
            platformControlCache.remove(cachedDrawable)
            removeMotionTracker(cachedDrawable)
            NativeLiquidGlass.detachDrawable(cachedDrawable)
            Reflect.set(helper, "blurDrawable", null)
            Reflect.call(helper, "ensureBlurDrawable")
            if (Reflect.fieldOrNull(helper, "blurDrawable") != null) {
                Reflect.call(proxy, "applyBlurConfig")
                Reflect.fieldOrNull(proxy, "myCallback")?.let { cb ->
                    runCatching { Reflect.call(proxy, "setCallbackInner", cb) }
                }
            }
        }
    }

    fun onMediaCoverColor(color: Int) {
        mediaCoverColorArgb = if ((color ushr 24) > 0) color else 0
    }

    fun onMediaCoverCleared() {
        mediaCoverColorArgb = 0
    }

    fun resolveMediaRimColor(host: View): Int {
        var cur: Any? = host
        var depth = 0
        var isMedia = false
        while (cur is View && depth < 7) {
            val name = cur.javaClass.name
            if (name.contains("MediaPanel", ignoreCase = true) ||
                name.contains("MediaViewHolder", ignoreCase = true) ||
                name.contains("MediaCarousel", ignoreCase = true) ||
                name.contains("MediaDetail", ignoreCase = true) ||
                name.startsWith("com.oplus.systemui.qs.media.") ||
                name.startsWith("com.oplus.systemui.media.controls.") ||
                name.startsWith("com.android.systemui.media.") ||
                name.startsWith("com.oplus.media.")) {
                isMedia = true
                // Read OplusQsBaseMediaPanelView.primaryColor80 directly so the 2x2 top-left
                // Control Center player always gets its album-art color even before/without
                // applyShadowAndOutlineLight firing.
                val directColor = runCatching {
                    val isDefault = Reflect.field(cur, "defaultCover") as? Boolean ?: false
                    if (isDefault) 0 else (Reflect.field(cur, "primaryColor80") as? Int ?: 0)
                }.getOrDefault(0)
                if (directColor != 0 && (directColor and 0x00FFFFFF) != 0) {
                    return directColor or 0xFF000000.toInt()
                }
            }
            cur = cur.parent
            depth++
        }
        return if (isMedia) mediaCoverColorArgb else 0
    }

    private val excludedHostMarkers = arrayOf(
        "com.oplus.systemui.volume.",
        "GlobalActions",
        "Shutdown",
        "GradientBlurImageView",
    )

    private val controlCenterPrefixes = arrayOf(
        "com.oplus.systemui.qs.",
        "com.android.systemui.qs.",
        "com.oplus.systemui.plugins.qs.",
        "com.oplus.systemui.media.",
        "com.oplus.systemui.common.dialog.",
        // The tile grid module draws its horizontal sliders in views of its own.
        "immo.controlcentre.",
    )

    private val notificationControlPrefixes = arrayOf(
        "com.oplus.systemui.notification.clearall.",
        "com.oplus.systemui.separate.OplusQSSimpleHeader",
        "com.oplus.systemui.statusbar.notification.OplusCloseAll",
        "com.oplus.systemui.notification.row.oplusgroup.",
        "com.oplus.systemui.media.controls.",
        "com.android.systemui.media.",
        "com.oplus.media.",
    )

    private val controlCenterDrawableMarkers = arrayOf(
        "MixColorTileDrawable",
        "MixColorPluginDrawable",
        "MixColorQsStaticBackground",
    )

    /**
     * Called right after ScrimControllerExImp.updateBehindMixConfig() writes the
     * stock full-screen backdrop platformMixConfig & blurRadius.
     */
    fun onScrimBehindUpdated(controller: Any) {
        val scrimController = runCatching { Reflect.call(controller, "getScrimController") }.getOrNull() ?: return
        runCatching { Reflect.call(scrimController, "getScrimInFront") as? View }.getOrNull()?.let {
            scrimFrontViewRef = WeakReference(it)
        }
        val scrimBehind = runCatching { Reflect.call(scrimController, "getScrimBehind") as? View }.getOrNull() ?: return
        scrimBehindViewRef = WeakReference(scrimBehind)
        val ext = runCatching { Reflect.call(scrimBehind, "getExt") }.getOrNull() ?: return
        val proxy = runCatching { Reflect.call(ext, "getViewBlurProxy") }.getOrNull() ?: return
        val config = runCatching { Reflect.call(proxy, "getBlurConfig") }.getOrNull() ?: return
        val stock = runCatching { NativeSurfacePreset.capture(config) }.getOrNull() ?: return
        val state = scrimStates.getOrPut(config) { ScrimState(stock) }
        state.original = stock
        state.modified = false
        applyScrimOverlay(scrimBehind, proxy, config, scrimBehind.context, force = true)
    }

    private fun isFrontScrimView(scrimView: View): Boolean {
        if (scrimFrontViewRef?.get() === scrimView) return true
        if (scrimBehindViewRef?.get() === scrimView) return false
        val id = scrimView.id
        if (id == View.NO_ID) return false
        val name = runCatching { scrimView.resources.getResourceEntryName(id) }.getOrNull()
        return name == "scrim_in_front"
    }

    /**
     * Called on every ScrimViewExImp.setBlurAmount(float, String) when pulling down
     * Control Center / Notification Shade (scrim_behind) or entering the Lock Screen
     * PIN Bouncer (scrim_in_front).
     */
    fun onScrimBlurAmount(scrimExt: Any, amount: Float) {
        val scrimView = runCatching { Reflect.call(scrimExt, "getScrimView") as? View }.getOrNull() ?: return
        if (isFrontScrimView(scrimView)) {
            if (scrimFrontViewRef?.get() !== scrimView) {
                scrimFrontViewRef = WeakReference(scrimView)
            }
            frontScrimBlurAmount = amount
            if (amount <= 0.001f) {
                frontScrimBackdropReady = false
            }
            return
        }
        val tracked = scrimBehindViewRef?.get()
        if (tracked == null) {
            scrimBehindViewRef = WeakReference(scrimView)
        }
        if (scrimBehindViewRef?.get() === scrimView) {
            scrimBlurAmount = amount
            MochiGlassEngine.onShadeAmount(amount, redraw = PanelSettings.read(scrimView.context).run { mochiGlassEngine && mochiMaterialize })
            if (amount <= 0.001f) {
                scrimBackdropReady = false
                return
            }
        } else if (amount <= 0.001f) {
            return
        }
        val proxy = runCatching { Reflect.call(scrimExt, "getViewBlurProxy") }.getOrNull() ?: return
        val config = runCatching { Reflect.call(proxy, "getBlurConfig") }.getOrNull() ?: return
        applyScrimOverlay(scrimView, proxy, config, scrimView.context, force = false)
    }

    /**
     * Records the shared shade backdrop for notification cards and control center tiles,
     * plus the front scrim used by lockscreen surfaces such as PIN keys.
     */
    fun onScrimDraw(view: View, canvas: Canvas, drawOriginal: (Canvas) -> Unit): Boolean {
        val isFront = view === scrimFrontViewRef?.get()
        if (!isFront && view !== scrimBehindViewRef?.get()) adoptVisibleScrim(view)
        val isBehind = !isFront && view === scrimBehindViewRef?.get()
        if (!isFront && !isBehind) return false
        val blurAmount = if (isFront) frontScrimBlurAmount else scrimBlurAmount
        if (!canvas.isHardwareAccelerated || view.width <= 0 || view.height <= 0 ||
            view.visibility != View.VISIBLE || view.alpha <= 0.01f || blurAmount <= 0.001f) {
            if (isFront) frontScrimBackdropReady = false else scrimBackdropReady = false
            return false
        }
        val scrimDrawable = runCatching { Reflect.field(view, "mDrawable") as? Drawable }.getOrNull()
        val drawableAlpha = scrimDrawable?.alpha ?: 0
        if (drawableAlpha <= 0) {
            if (isFront) frontScrimBackdropReady = false else scrimBackdropReady = false
            return false
        }
        view.getLocationInSurface(scrimSurfaceLoc)
        val surfLeft = scrimSurfaceLoc[0]
        val surfTop = scrimSurfaceLoc[1]
        val surfRight = surfLeft + view.width
        val surfBottom = surfTop + view.height
        val prevSurf = if (isFront) frontScrimSurfaceRect else scrimSurfaceRect
        if (prevSurf == null ||
            prevSurf.left != surfLeft || prevSurf.top != surfTop ||
            prevSurf.right != surfRight || prevSurf.bottom != surfBottom
        ) {
            val rect = Rect(surfLeft, surfTop, surfRight, surfBottom)
            if (isFront) frontScrimSurfaceRect = rect else scrimSurfaceRect = rect
        }
        val lastDrawable = if (isFront) lastFrontScrimDrawableRef?.get() else lastScrimDrawableRef?.get()
        val baseDrawable = if (isFront) frontScrimBaseDrawableRef?.get() else scrimBaseDrawableRef?.get()
        if (scrimDrawable != null && (lastDrawable !== scrimDrawable || baseDrawable == null)) {
            resolveScrimBaseDrawable(view, scrimDrawable)?.let { resolved ->
                if (isFront) {
                    frontScrimBaseDrawableRef = WeakReference(resolved)
                    lastFrontScrimDrawableRef = WeakReference(scrimDrawable)
                } else {
                    scrimBaseDrawableRef = WeakReference(resolved)
                    lastScrimDrawableRef = WeakReference(scrimDrawable)
                }
            }
        }
        val node = if (isFront) frontScrimBackdropNode else scrimBackdropNode
        node.setPosition(0, 0, view.width, view.height)
        val rec = node.beginRecording(view.width, view.height)
        try {
            drawOriginal(rec)
        } finally {
            node.endRecording()
        }
        if (isFront) {
            frontScrimBackdropReady = node.hasDisplayList()
        } else {
            val restored = !scrimBackdropReady && node.hasDisplayList()
            scrimBackdropReady = node.hasDisplayList()
            // Tiles that fell back to their own blur have to be drawn again with the shared backdrop.
            if (restored) NativeLiquidGlass.invalidateScope(LiquidGlassScope.CONTROL_CENTER)
        }
        return false
    }

    private fun liveBlurAmount(scrimView: View): Float = runCatching {
        val ext = Reflect.call(scrimView, "getExt") ?: return 0f
        val proxy = Reflect.call(ext, "getViewBlurProxy") ?: return 0f
        (Reflect.call(proxy, "getBlurAmount") as? Float)?.takeIf { it.isFinite() } ?: 0f
    }.getOrDefault(0f)

    /** Follows another scrim when it is the one that blurs the shade and the tracked one is idle. */
    private fun adoptVisibleScrim(view: View) {
        val tracked = scrimBehindViewRef?.get()
        if (tracked != null && scrimBlurAmount > 0.001f && tracked.visibility == View.VISIBLE) return
        if (isFrontScrimView(view) || view.visibility != View.VISIBLE || view.alpha <= 0.01f) return
        val amount = liveBlurAmount(view)
        if (amount <= 0.001f) return
        scrimBehindViewRef = WeakReference(view)
        scrimBlurAmount = amount
        MochiGlassEngine.onShadeAmount(amount, redraw = false)
        ModuleDebugLog.i("GlassSoundbar", "Shade backdrop now follows another scrim: amount=$amount")
    }

    private var lastBackdropReason = ""
    private var backdropReasonLogs = 0

    /**
     * Called while a Control Center tile draws without the shared backdrop. The capture is dropped
     * whenever the blur amount passes through zero, and an unchanged scrim is never drawn again by
     * itself, for example after paging back from the notifications. Asks for one more scrim frame.
     */
    fun recoverScrimBackdrop(host: View) {
        val scrim = scrimBehindViewRef?.get()
        val live = scrim?.let(::liveBlurAmount) ?: 0f
        val reason = when {
            scrim == null -> "no scrim"
            scrim.windowToken == null || scrim.windowToken !== host.windowToken -> "other window"
            scrim.visibility != View.VISIBLE -> "scrim hidden"
            scrimBlurAmount <= 0.001f && live <= 0.001f -> "no blur amount"
            scrimBlurAmount <= 0.001f -> "blur amount out of date"
            !scrimBackdropReady -> "capture dropped"
            else -> "not invertible"
        }
        if (reason != lastBackdropReason && backdropReasonLogs < 30) {
            lastBackdropReason = reason
            backdropReasonLogs++
            ModuleDebugLog.i(
                "GlassSoundbar",
                "Control Center backdrop missing: $reason tracked=$scrimBlurAmount live=$live ready=$scrimBackdropReady host=${host.javaClass.simpleName}",
            )
        }
        if (scrim == null || reason != "capture dropped" && reason != "blur amount out of date") return
        if (scrimBlurAmount <= 0.001f) {
            scrimBlurAmount = live
            MochiGlassEngine.onShadeAmount(live, redraw = false)
        }
        scrim.postInvalidateOnAnimation()
    }

    /**
     * Prevents replaying [scrimBackdropNode] / [frontScrimBackdropNode] inside scaled/transformed
     * Liquid Glass views (such as Control Center secondary dialogs animating from 0.45x -> 1.0x)
     * from overwriting ScrimView's BaseDrawable.curPosition with the glass view's transformed rect.
     */
    fun sanitizeScrimBlurPosition(baseDrawable: Any, rect: Rect) {
        val expected = when {
            baseDrawable === scrimBaseDrawableRef?.get() -> scrimSurfaceRect
            baseDrawable === frontScrimBaseDrawableRef?.get() -> frontScrimSurfaceRect
            else -> null
        } ?: return
        // Allow positionLost (empty / LOST_POSITION_RECT) to pass through cleanly so
        // ContinuousBlurDrawable unregisters when the shade or bouncer closes.
        if (rect.width() <= 0 || rect.height() <= 0) return
        if (expected.width() <= 0 || expected.height() <= 0) return
        if (rect.left != expected.left || rect.top != expected.top ||
            rect.right != expected.right || rect.bottom != expected.bottom
        ) {
            rect.set(expected)
        }
    }

    private fun resolveScrimBaseDrawable(scrimView: View, scrimDrawable: Drawable): Any? {
        unwrapPostEffectBaseDrawable(scrimDrawable)?.let { return it }
        val ext = runCatching { Reflect.call(scrimView, "getExt") }.getOrNull() ?: return null
        val proxy = runCatching { Reflect.call(ext, "getViewBlurProxy") }.getOrNull() ?: return null
        val platform = runCatching { Reflect.call(proxy, "getPlatformBlurDrawable") }.getOrNull()
            ?: runCatching { Reflect.field(proxy, "mPlatformBlurDrawable") }.getOrNull()
            ?: runCatching { Reflect.field(proxy, "platformBlurDrawable") }.getOrNull()
        return platform?.let(::unwrapPostEffectBaseDrawable)
    }

    private fun unwrapPostEffectBaseDrawable(candidate: Any?, depth: Int = 0): Any? {
        if (candidate == null || depth > 4) return null
        var cls: Class<*>? = candidate.javaClass
        while (cls != null) {
            if (cls.name == "com.oplus.posteffect.drawable.BaseDrawable") return candidate
            cls = cls.superclass
        }
        for (getter in arrayOf("getBlurDrawable", "getPlatformBlurDrawable")) {
            runCatching { Reflect.call(candidate, getter) }.getOrNull()
                ?.let { unwrapPostEffectBaseDrawable(it, depth + 1) }
                ?.let { return it }
        }
        for (field in arrayOf("blurDrawable", "platformBlurDrawable", "currentDrawable")) {
            runCatching { Reflect.field(candidate, field) }.getOrNull()
                ?.let { unwrapPostEffectBaseDrawable(it, depth + 1) }
                ?.let { return it }
        }
        return null
    }

    /**
     * Draws the captured blurred ScrimView backdrop aligned to [host]'s [bounds]
     * using exact global transform matrices so swipes, scrolls, and scale animations
     * stay pixel-locked to the stationary backdrop behind the glass.
     */
    fun drawCapturedScrimBackdrop(
        canvas: Canvas,
        host: View,
        bounds: Rect,
        scope: LiquidGlassScope = LiquidGlassScope.CONTROL_CENTER,
    ): Boolean {
        if (scope == LiquidGlassScope.LOCKSCREEN) {
            if (drawCapturedNode(canvas, host, bounds, scrimFrontViewRef?.get(), frontScrimBackdropNode, frontScrimBackdropReady, frontScrimBlurAmount)) {
                return true
            }
        }
        return drawCapturedNode(canvas, host, bounds, scrimBehindViewRef?.get(), scrimBackdropNode, scrimBackdropReady, scrimBlurAmount)
    }

    private val gridSliders = WeakHashMap<View, Boolean>()
    private val gridSliderFills = WeakHashMap<Drawable, Boolean>()
    private var gridDrawHost: WeakReference<View>? = null
    private var gridDrawTime = -1L

    /**
     * A horizontal slider of the tile grid module: a view of its own around the stock slider. Its class name is
     * shortened in released builds, so only its structure tells.
     */
    fun isGridSlider(host: View): Boolean = gridSliders.getOrPut(host) {
        val name = host.javaClass.name
        if (host !is android.view.ViewGroup || STOCK_PACKAGES.any { name.startsWith(it) }) return@getOrPut false
        (0 until host.childCount).any { index ->
            val child = host.getChildAt(index).javaClass.name
            child.contains("Slider") || child.contains("SeekBar")
        }
    }

    private val STOCK_PACKAGES = arrayOf("com.oplus.", "com.oplusos.", "com.android.", "com.coui.", "android.", "androidx.")

    /**
     * Such a slider draws its track and then its filled part, both as surfaces of the same view. The first one in
     * a frame is the track. The answer is kept, because the two never change places.
     */
    fun isGridSliderFill(host: View, drawable: Drawable): Boolean {
        if (!isGridSlider(host)) return false
        val first = gridDrawHost?.get() !== host || gridDrawTime != host.drawingTime
        gridDrawHost = WeakReference(host)
        gridDrawTime = host.drawingTime
        return gridSliderFills.getOrPut(drawable) {
            ModuleDebugLog.i("GlassSoundbar", "Grid slider ${if (first) "track" else "fill"}: ${host.width}x${host.height} ${host.javaClass.name}")
            !first
        }
    }

    /** The background of a notification row, as opposed to the shade's buttons, media and other cards. */
    fun isNotificationCard(drawable: Drawable): Boolean = notificationMap.containsKey(drawable)

    fun isFloatingNotification(drawable: Drawable): Boolean = notificationMap[drawable]?.isHeadsUp == true

    /** How far the shade and its shared picture have come in, from 0 to 1. */
    fun shadeAmount(): Float = if (scrimBackdropReady) scrimBlurAmount.coerceIn(0f, 1f) else 0f

    fun isShadeBackdropShown(): Boolean = scrimBackdropReady && scrimBlurAmount > 0.001f

    /**
     * Placement of the captured blurred backdrop relative to [bounds]. [area] receives the part it
     * covers. Returns null under the same conditions in which [drawCapturedScrimBackdrop] draws nothing.
     */
    fun capturedBackdrop(host: View, bounds: Rect, scope: LiquidGlassScope, matrix: Matrix, area: android.graphics.RectF): RenderNode? {
        if (scope == LiquidGlassScope.LOCKSCREEN) {
            placeCapturedNode(host, bounds, scrimFrontViewRef?.get(), frontScrimBackdropNode, frontScrimBackdropReady, frontScrimBlurAmount, matrix, area)
                ?.let { return it }
        }
        return placeCapturedNode(host, bounds, scrimBehindViewRef?.get(), scrimBackdropNode, scrimBackdropReady, scrimBlurAmount, matrix, area)
    }

    private fun placeCapturedNode(
        host: View, bounds: Rect, scrimView: View?, node: RenderNode, ready: Boolean, blurAmount: Float,
        matrix: Matrix, area: android.graphics.RectF,
    ): RenderNode? {
        if (!ready || !node.hasDisplayList() || scrimView == null) return null
        if (scrimView.windowToken == null || scrimView.windowToken !== host.windowToken) return null
        if (scrimView.visibility != View.VISIBLE || blurAmount <= 0.001f) return null
        hostToGlobal.reset()
        host.transformMatrixToGlobal(hostToGlobal)
        if (!hostToGlobal.invert(globalToHost)) return null
        matrix.reset()
        scrimView.transformMatrixToGlobal(matrix)
        matrix.postConcat(globalToHost)
        matrix.postTranslate(-bounds.left.toFloat(), -bounds.top.toFloat())
        area.set(0f, 0f, scrimView.width.toFloat(), scrimView.height.toFloat())
        matrix.mapRect(area)
        return node
    }

    private fun drawCapturedNode(
        canvas: Canvas,
        host: View,
        bounds: Rect,
        scrimView: View?,
        node: RenderNode,
        ready: Boolean,
        blurAmount: Float,
    ): Boolean {
        if (!ready || !node.hasDisplayList() || scrimView == null) return false
        if (scrimView.windowToken == null || scrimView.windowToken !== host.windowToken) return false
        if (scrimView.visibility != View.VISIBLE || blurAmount <= 0.001f) return false
        hostToGlobal.reset()
        host.transformMatrixToGlobal(hostToGlobal)
        if (!hostToGlobal.invert(globalToHost)) return false
        scrimToGlobal.reset()
        scrimView.transformMatrixToGlobal(scrimToGlobal)
        scrimToBounds.set(scrimToGlobal)
        scrimToBounds.postConcat(globalToHost)
        scrimToBounds.postTranslate(-bounds.left.toFloat(), -bounds.top.toFloat())
        canvas.save()
        canvas.concat(scrimToBounds)
        canvas.drawRenderNode(node)
        canvas.restore()
        return true
    }

    /** A Control Center surface that the ROM draws by itself, because its glass is off. */
    internal class PlainSurface(val host: View, val role: LiquidGlassSurfaceRole, val config: Any?)

    fun plainSurface(drawable: Drawable): PlainSurface? {
        val entry = autoBlurCache[drawable]?.takeIf { it.kind == AutoBlurKind.CONTROL_CENTER } ?: return null
        if (NativeLiquidGlass.isAttached(drawable)) return null
        return PlainSurface(entry.host?.get() ?: return null, entry.role, entry.config)
    }

    fun plainTouchSurfaces(root: View): List<GlassTouchEffects.Surface> = autoBlurCache.entries.mapNotNull { (drawable, entry) ->
        if (entry.kind != AutoBlurKind.CONTROL_CENTER || NativeLiquidGlass.isAttached(drawable)) return@mapNotNull null
        val host = entry.host?.get()?.takeIf { it.rootView === root } ?: return@mapNotNull null
        GlassTouchEffects.Surface(drawable, host, entry.role, LiquidGlassScope.CONTROL_CENTER)
    }

    fun prepareAutoBlur(drawable: Drawable) {
        val entry = autoBlurCache.getOrPut(drawable) { classifyAutoBlur(drawable) }
        when (entry.kind) {
            AutoBlurKind.NONE, AutoBlurKind.LOCKSCREEN_CAPSULE -> return
            AutoBlurKind.SCRIM_BACKDROP -> {
                val host = entry.host?.get() ?: return
                val proxy = entry.proxy ?: return
                val config = entry.config ?: return
                applyScrimOverlay(host, proxy, config, host.context, force = false)
                return
            }
            AutoBlurKind.CONTROL_CENTER -> {
                val host = entry.host?.get() ?: return
                val proxy = entry.proxy ?: return
                val settings = PanelSettings.read(host.context)
                if (settings.enabled && isControlCenterSurfaceEnabled(settings, host)) {
                    if (entry.lastSettings == settings &&
                        NativeLiquidGlass.isAttached(drawable)) return
                    val night = settings.isNight(host.context)
                    val useSliderParams = entry.role == LiquidGlassSurfaceRole.SLIDER_TRACK ||
                        entry.role == LiquidGlassSurfaceRole.BUTTON
                    val tone = if (useSliderParams) {
                        if (night) settings.liquidSliderDarkTone else settings.liquidSliderTone
                    } else {
                        if (night) settings.liquidPanelDarkTone else settings.liquidPanelTone
                    }
                    val eff = settings.forFeature(LiquidGlassFeature.CONTROL_CENTER)
                    if (NativeLiquidGlass.attachWithProxy(
                            host = host,
                            drawable = drawable,
                            proxy = proxy,
                            role = entry.role,
                            style = settings.glassStyle,
                            tone = tone,
                            highlightEnabled = true,
                            tintEnabled = settings.shadeGlassWhiteVeil,
                            manageConfig = true,
                            dispersion = settings.dispersion,
                            opacityScale = eff.glassOpacityScale(),
                            opticalParams = eff.effectiveOpticalParams(settings.glassStyle),
                            scope = LiquidGlassScope.CONTROL_CENTER,
                            radiusDp = settings.glassCornerRadiusDp,
                        )) {
                        // Otherwise diagnostics only start once the volume panel has been opened.
                        ModuleDebugLog.initialize(host.context)
                        entry.lastSettings = settings
                        ensureMotionTracker(host, drawable)
                    }
                } else if (entry.lastSettings != null) {
                    entry.lastSettings = null
                    removeMotionTracker(drawable)
                    NativeLiquidGlass.detachDrawable(drawable)
                }
            }
            AutoBlurKind.NOTIFICATION_CONTROL -> {
                val host = entry.host?.get() ?: return
                val proxy = entry.proxy ?: return
                attachNotificationControl(host, drawable, proxy, entry)
            }
        }
    }

    private fun attachNotificationControl(
        host: View,
        drawable: Drawable,
        proxy: Any,
        entry: AutoBlurEntry,
    ) {
        val settings = PanelSettings.read(host.context)
        val feature = when {
            isFullScreenBannerHost(host) -> LiquidGlassFeature.HEADS_UP
            isFluidCloudCardHost(host) -> LiquidGlassFeature.FLUID_CLOUD
            isNotificationOverlayHost(host) -> LiquidGlassFeature.LOCKSCREEN
            isCompactMediaHost(host) && isControlCenterHost(host) -> LiquidGlassFeature.CONTROL_CENTER
            isLockscreenNotificationHost(host) -> LiquidGlassFeature.LOCKSCREEN
            else -> LiquidGlassFeature.NOTIFICATION
        }
        val enabledForEntry = settings.enabled && if (feature == LiquidGlassFeature.CONTROL_CENTER) {
            isControlCenterSurfaceEnabled(settings, host)
        } else {
            isFeatureEnabled(settings, feature)
        }
        if (enabledForEntry) {
            if (isFullScreenBannerHost(host)) {
                registerFloatingBlurHost(host, resolveSurfaceControl(host), isHeadsUp = false)
            }
            if (entry.lastSettings == settings &&
                entry.lastFeature == feature && NativeLiquidGlass.isAttached(drawable)) return
            val night = settings.isNight(host.context)
            val tone = if (night) settings.liquidPanelDarkTone else settings.liquidPanelTone
            val eff = settings.forFeature(feature)
            if (NativeLiquidGlass.attachWithProxy(
                    host = host,
                    drawable = drawable,
                    proxy = proxy,
                    role = entry.role,
                    style = settings.glassStyle,
                    tone = tone,
                    highlightEnabled = true,
                    tintEnabled = settings.shadeGlassWhiteVeil,
                    manageConfig = true,
                    dispersion = settings.dispersion,
                    opacityScale = eff.glassOpacityScale(),
                    opticalParams = eff.effectiveOpticalParams(settings.glassStyle),
                    scope = LiquidGlassScope.NOTIFICATION,
                    radiusDp = settings.glassCornerRadiusDp,
                )) {
                entry.lastSettings = settings
                entry.lastFeature = feature
                ensureMotionTracker(host, drawable)
            }
        } else if (entry.lastSettings != null) {
            if (isFloatingHostRegistered(host)) {
                unregisterFloatingBlurHost(host)
            }
            entry.lastSettings = null
            entry.lastFeature = null
            removeMotionTracker(drawable)
            NativeLiquidGlass.detachDrawable(drawable)
        }
    }

    fun registerPlatformBlur(proxy: Any, drawable: Drawable) {
        if (drawable.javaClass.simpleName != "PlatformBlurDrawable") return
        val host = runCatching { Reflect.call(proxy, "getView") as? View }.getOrNull() ?: return
        checkPluginClassLoader(host)
        val config = runCatching { Reflect.call(proxy, "getBlurConfig") }.getOrNull()
        if (host.javaClass.name.contains("CapsuleEarView") && config != null) {
            val state = capsuleEarMap.getOrPut(drawable) {
                CapsuleEarState(
                    host = WeakReference(host),
                    proxy = proxy,
                    config = config,
                    stroke = runCatching { Reflect.call(config, "getGradientStrokeLineParam") }.getOrNull(),
                    optics = runCatching { Reflect.call(config, "getOpticsParams") }.getOrNull(),
                    innerShadow = runCatching { Reflect.call(config, "getInnerShadowParams") }.getOrNull(),
                )
            }
            syncCapsuleEarHighlight(state, drawable)
            return
        }
        if (notificationMap.containsKey(drawable) || platformControlCache.containsKey(drawable)) return
        val isFullScreen = config != null &&
            runCatching { Reflect.field(config, "isFullScreen") as? Boolean }.getOrNull() == true
        if (isFullScreen) {
            if (host === scrimBehindViewRef?.get()) {
                unwrapPostEffectBaseDrawable(drawable)?.let { baseDrawable ->
                    scrimBaseDrawableRef = WeakReference(baseDrawable)
                }
            } else if (isFrontScrimView(host)) {
                scrimFrontViewRef = WeakReference(host)
                unwrapPostEffectBaseDrawable(drawable)?.let { baseDrawable ->
                    frontScrimBaseDrawableRef = WeakReference(baseDrawable)
                }
            }
            return
        }
        if (isCustomRowHost(host) || isNotificationOverlayHost(host) || isFullScreenBannerHost(host) || isFluidCloudCardHost(host) || matchesNotificationControl(host)) {
            val role = if (isCustomRowHost(host) || isNotificationOverlayHost(host) || isFullScreenBannerHost(host) || isFluidCloudCardHost(host) || isCompactMediaHost(host)) {
                LiquidGlassSurfaceRole.PANEL
            } else {
                LiquidGlassSurfaceRole.BUTTON
            }
            platformControlCache[drawable] = AutoBlurEntry(
                AutoBlurKind.NOTIFICATION_CONTROL,
                WeakReference(host),
                proxy,
                config,
                role,
            )
        }
    }

    private fun syncCapsuleEarHighlight(state: CapsuleEarState, drawable: Drawable) {
        val host = state.host.get() ?: return
        val settings = PanelSettings.read(host.context)
        val shouldStrip = settings.enabled && settings.lockscreenLiquidGlass
        if (shouldStrip) {
            runCatching {
                var changed = false
                if (Reflect.call(state.config, "getGradientStrokeLineParam") != null) {
                    Reflect.call(state.config, "setGradientStrokeLineParam", null)
                    changed = true
                }
                if (Reflect.call(state.config, "getOpticsParams") != null) {
                    Reflect.call(state.config, "setOpticsParams", null)
                    changed = true
                }
                if (Reflect.call(state.config, "getInnerShadowParams") != null) {
                    Reflect.call(state.config, "setInnerShadowParams", null)
                    changed = true
                }
                if (changed) Reflect.call(state.proxy, "applyBlurConfig")
                val renderer = Reflect.call(drawable, "getBlurDrawable")
                if (renderer != null) {
                    runCatching { Reflect.call(renderer, "setGradientStrokeLineParams", null) }
                    runCatching { Reflect.call(renderer, "setInnerShadowParams", null) }
                }
                state.stripped = true
            }
        } else if (state.stripped) {
            runCatching {
                Reflect.call(state.config, "setGradientStrokeLineParam", state.stroke)
                Reflect.call(state.config, "setOpticsParams", state.optics)
                Reflect.call(state.config, "setInnerShadowParams", state.innerShadow)
                Reflect.call(state.proxy, "applyBlurConfig")
                state.stripped = false
            }
        }
    }

    private fun applyScrimOverlay(scrimView: View?, proxy: Any, config: Any, context: Context, force: Boolean) {
        val settings = PanelSettings.read(context)
        val state = scrimStates.getOrPut(config) {
            val captured = runCatching { NativeSurfacePreset.capture(config) }.getOrNull() ?: return
            ScrimState(captured)
        }
        val activeTone = if (settings.enabled) settings.shadeOverlayTone.coerceIn(-1f, 1f) else 0f
        val activeOpacity = if (settings.enabled) settings.shadeBackdropOpacity.coerceIn(0f, 1f) else PanelSettings.DEFAULT_TINT_OPACITY
        val activeBlurScale = if (settings.enabled) settings.shadeBlurScale.coerceIn(0f, 1f) else PanelSettings.DEFAULT_TINT_OPACITY
        if (!force &&
            abs(state.lastTone - activeTone) <= 0.001f &&
            abs(state.lastOpacity - activeOpacity) <= 0.001f &&
            abs(state.lastBlurScale - activeBlurScale) <= 0.001f) {
            return
        }
        state.lastTone = activeTone
        state.lastOpacity = activeOpacity
        state.lastBlurScale = activeBlurScale

        val isDefaultOverlay = abs(activeTone) <= 0.001f && abs(activeOpacity - PanelSettings.DEFAULT_TINT_OPACITY) <= 0.001f
        val isDefaultBlur = abs(activeBlurScale - PanelSettings.DEFAULT_TINT_OPACITY) <= 0.001f
        if (isDefaultOverlay && isDefaultBlur) {
            if (state.modified) {
                runCatching {
                    state.original.applyTo(config)
                    Reflect.call(proxy, "applyBlurConfig")
                    scrimView?.invalidate()
                }
                state.modified = false
            }
            return
        }

        val opacityScale = (activeOpacity / PanelSettings.DEFAULT_TINT_OPACITY).coerceIn(0f, 2f)
        val blurFactor = (activeBlurScale / PanelSettings.DEFAULT_TINT_OPACITY).coerceIn(0f, 2f)
        val toneAmount = activeTone * 0.55f
        runCatching {
            // ColorOS fades the backdrop through its blur radius and removes it at radius 0. With almost no
            // radius left there is nothing to fade, so the whole shade switches on and off in one frame.
            val shortFade = blurFactor < 0.5f
            val minimum = if (shortFade) MIN_SCRIM_RADIUS.coerceAtMost(state.original.radius) else 0
            val targetRadius = (state.original.radius * blurFactor).roundToInt().coerceIn(minimum, 300)
            val targetMotionRadius = state.original.motionRadius?.let {
                (it * blurFactor).roundToInt().coerceIn(minimum.coerceAtMost(it), 300)
            }
            val fade = if (shortFade) true else null
            Reflect.call(config, "setBlurRadius", targetRadius)
            if (targetMotionRadius != null) {
                Reflect.call(config, "setMotionBlurRadius", targetMotionRadius)
            }

            if (opacityScale <= 0.001f) {
                val none = NativeLiquidGlass.clearMixConfig(proxy.javaClass.classLoader)
                if (none != null) Reflect.call(config, "setPlatformMixConfig", none)
                Reflect.call(config, "setMotionBlurMixConfig", null)
                Reflect.call(config, "setBlurColor", 0)
                Reflect.call(proxy, "applyBlurConfig")
                NativeLiquidGlass.clearProxyPlatformShader(proxy)
            } else {
                val adjustedPlatform = if (isDefaultOverlay && fade == null) {
                    state.original.platformMix
                } else {
                    NativePanelTone.adjustMix(state.original.platformMix, toneAmount, fade, copy = true, opacityScale = opacityScale)
                }
                val adjustedMotion = if (isDefaultOverlay && fade == null) {
                    state.original.motionMix
                } else {
                    NativePanelTone.adjustMix(state.original.motionMix, toneAmount, fade, copy = true, opacityScale = opacityScale)
                }
                val adjustedColor = if (isDefaultOverlay) {
                    state.original.color
                } else {
                    NativePanelTone.adjustColor(state.original.color, toneAmount, opacityScale)
                }
                val liveMirrorScale = runCatching {
                    val curMix = Reflect.call(config, "getPlatformMixConfig")
                    curMix?.let { Reflect.call(it, "getMirrorScale") as? Float }
                }.getOrNull()
                if (liveMirrorScale != null && adjustedPlatform != null) {
                    runCatching { Reflect.call(adjustedPlatform, "setMirrorScale", liveMirrorScale) }
                }
                Reflect.call(config, "setPlatformMixConfig", adjustedPlatform)
                Reflect.call(config, "setMotionBlurMixConfig", adjustedMotion)
                Reflect.call(config, "setBlurColor", adjustedColor)
                Reflect.call(proxy, "applyBlurConfig")
            }
            scrimView?.invalidate()
            state.modified = true
            ModuleDebugLog.i(
                "GlassSoundbar",
                "Shade backdrop: radius ${state.original.radius}->$targetRadius motion ${state.original.motionRadius}->$targetMotionRadius " +
                    "overlay=$opacityScale fade=$fade mix=${state.original.platformMix}",
            )
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Scrim backdrop overlay/blur update failed", it) }
    }

    fun prepareNotification(ext: Any, fallbackDrawable: Drawable?) {
        val bgView = runCatching { Reflect.call(ext, "getBgView") as? View }.getOrNull() ?: return
        val proxy = runCatching { Reflect.call(ext, "getViewBlurProxy") }.getOrNull() ?: return
        val settings = PanelSettings.read(bgView.context)
        val feature = resolveNotificationFeature(bgView, ext)
        val isHeadsUp = feature == LiquidGlassFeature.HEADS_UP
        if (isHeadsUp && settings.enabled && settings.headsUpLiquidGlass) {
            registerFloatingBlurHost(bgView, resolveSurfaceControl(bgView), isHeadsUp = true)
            bypassPlatformExcludeRules(proxy, bypass = true)
            runCatching {
                if (Reflect.call(proxy, "getBlurEnabled") != true) {
                    Reflect.call(proxy, "setBlurEnabled", true)
                }
            }
            val platformStaticType = platformStaticBlurType(proxy.javaClass.classLoader)
            val currentType = runCatching { Reflect.call(proxy, "getBlurType") }.getOrNull()
            if (platformStaticType != null && currentType !== platformStaticType) {
                runCatching { Reflect.call(proxy, "setBlurType", platformStaticType) }
                bypassPlatformExcludeRules(proxy, bypass = true)
            }
        } else {
            if (isHeadsUp) {
                bypassPlatformExcludeRules(proxy, bypass = false)
            }
            if (isFloatingHostRegistered(bgView)) {
                unregisterFloatingBlurHost(bgView)
            }
        }
        syncPlatformBlurWindow(proxy, bgView)
        val actual = runCatching { Reflect.call(proxy, "getBlurDrawable", fallbackDrawable) as? Drawable }
            .getOrNull() ?: return
        if (actual.javaClass.simpleName != "PlatformBlurDrawable") return

        val previous = notificationMap[actual]
        val entry = if (previous != null && previous.host.get() === bgView &&
            previous.proxy === proxy && previous.extRef?.get() === ext
        ) previous else {
            if (previous != null) {
                removeMotionTracker(actual)
                NativeLiquidGlass.detachDrawable(actual)
            }
            NotificationEntry(WeakReference(bgView), proxy, extRef = WeakReference(ext)).also {
                notificationMap[actual] = it
            }
        }
        entry.isHeadsUp = isHeadsUp

        val enabledForNotification = settings.enabled && isFeatureEnabled(settings, feature)
        if (enabledForNotification) {
            if (entry.lastSettings == settings &&
                entry.lastFeature == feature && NativeLiquidGlass.matchesNotification(actual, bgView, proxy)) return
            val night = settings.isNight(bgView.context)
            val tone = if (night) settings.liquidPanelDarkTone else settings.liquidPanelTone
            val eff = settings.forFeature(feature)
            if (NativeLiquidGlass.attachWithProxy(
                    host = bgView,
                    drawable = actual,
                    proxy = proxy,
                    role = LiquidGlassSurfaceRole.PANEL,
                    style = settings.glassStyle,
                    tone = tone,
                    highlightEnabled = true,
                    tintEnabled = settings.shadeGlassWhiteVeil,
                    manageConfig = true,
                    dispersion = settings.dispersion,
                    opacityScale = eff.glassOpacityScale(),
                    opticalParams = eff.effectiveOpticalParams(settings.glassStyle),
                    scope = LiquidGlassScope.NOTIFICATION,
                    radiusDp = settings.glassCornerRadiusDp,
                )) {
                entry.lastSettings = settings
                entry.lastFeature = feature
                ensureMotionTracker(bgView, actual)
            }
        } else if (entry.lastSettings != null) {
            if (isFloatingHostRegistered(bgView)) {
                unregisterFloatingBlurHost(bgView)
            }
            entry.lastSettings = null
            entry.lastFeature = null
            removeMotionTracker(actual)
            NativeLiquidGlass.detachDrawable(actual)
        }
    }

    fun drawNotificationPlatform(drawable: Drawable, canvas: Canvas, drawOriginal: (Canvas) -> Unit): Boolean {
        if (drawingNotification.get() == true || NativeLiquidGlass.isDrawing()) return false
        val notifEntry = notificationMap[drawable]
        if (notifEntry != null) {
            val host = notifEntry.host.get() ?: return false
            run {
                val liveSettings = PanelSettings.read(host.context)
                val liveFeature = resolveNotificationFeature(host, notifEntry.extRef?.get())
                val liveHeadsUp = liveFeature == LiquidGlassFeature.HEADS_UP
                notifEntry.isHeadsUp = liveHeadsUp
                val enabledNow = liveSettings.enabled && isFeatureEnabled(liveSettings, liveFeature)
                if (!enabledNow) {
                    if (notifEntry.lastSettings == null) return false
                    if (isFloatingHostRegistered(host)) {
                        unregisterFloatingBlurHost(host)
                    }
                    notifEntry.lastSettings = null
                    notifEntry.lastFeature = null
                    removeMotionTracker(drawable)
                    NativeLiquidGlass.detachDrawable(drawable)
                    return false
                }
                if (notifEntry.lastFeature != liveFeature || notifEntry.lastSettings != liveSettings ||
                    !NativeLiquidGlass.matchesNotification(drawable, host, notifEntry.proxy)
                ) {
                    val night = liveSettings.isNight(host.context)
                    val tone = if (night) liveSettings.liquidPanelDarkTone else liveSettings.liquidPanelTone
                    val eff = liveSettings.forFeature(liveFeature)
                    if (NativeLiquidGlass.attachWithProxy(
                            host = host,
                            drawable = drawable,
                            proxy = notifEntry.proxy,
                            role = LiquidGlassSurfaceRole.PANEL,
                            style = liveSettings.glassStyle,
                            tone = tone,
                            highlightEnabled = true,
                            tintEnabled = liveSettings.shadeGlassWhiteVeil,
                            manageConfig = true,
                            dispersion = liveSettings.dispersion,
                            opacityScale = eff.glassOpacityScale(),
                            opticalParams = eff.effectiveOpticalParams(liveSettings.glassStyle),
                            scope = LiquidGlassScope.NOTIFICATION,
                            radiusDp = liveSettings.glassCornerRadiusDp,
                        )
                    ) {
                        notifEntry.lastSettings = liveSettings
                        notifEntry.lastFeature = liveFeature
                    } else return false
                }
                if (liveHeadsUp && !floatingBlurActive) {
                    registerFloatingBlurHost(host, resolveSurfaceControl(host), isHeadsUp = true)
                }
            }
            drawingNotification.set(true)
            return try {
                NativeLiquidGlass.clearPlatformShader(drawable)
                NativeLiquidGlass.draw(drawable, canvas, drawOriginal)
            } finally {
                drawingNotification.set(false)
            }
        }
        capsuleEarMap[drawable]?.let { earState ->
            syncCapsuleEarHighlight(earState, drawable)
            return false
        }
        val controlEntry = platformControlCache[drawable] ?: lockscreenCapsuleCache[drawable] ?: return false
        val host = controlEntry.host?.get() ?: return false
        val proxy = controlEntry.proxy ?: return false
        if (controlEntry.kind == AutoBlurKind.LOCKSCREEN_CAPSULE) {
            attachLockscreenCapsule(host, drawable, proxy, controlEntry)
        } else {
            attachNotificationControl(host, drawable, proxy, controlEntry)
        }
        if (controlEntry.lastSettings == null || !NativeLiquidGlass.isAttached(drawable)) return false
        drawingNotification.set(true)
        return try {
            NativeLiquidGlass.clearPlatformShader(drawable)
            val drawn = NativeLiquidGlass.draw(drawable, canvas, drawOriginal)
            if (drawn && isFluidCloudCardHost(host)) {
                controlEntry.lastSettings?.let { settings ->
                    drawFluidCloudTopGradientIfNeeded(canvas, host, drawable, settings)
                }
            }
            drawn
        } finally {
            drawingNotification.set(false)
        }
    }

    fun prepareLockscreenCapsule(helper: Any, host: View) {
        val smoothProxy = runCatching { Reflect.field(helper, "smoothSharedViewBlurProxy") }.getOrNull()
        val mainProxy = runCatching { Reflect.field(helper, "viewBlurProxy") }.getOrNull()
        var proxy: Any? = smoothProxy
        var drawable = smoothProxy?.let {
            runCatching { Reflect.call(it, "getBlurDrawable", null) as? Drawable }.getOrNull()
        }
        if (drawable == null && mainProxy != null) {
            proxy = mainProxy
            drawable = runCatching { Reflect.call(mainProxy, "getBlurDrawable", null) as? Drawable }.getOrNull()
        }
        if (drawable == null || proxy == null) return
        if (drawable.javaClass.simpleName == "PlatformBlurDrawable") {
            val config = runCatching { Reflect.call(proxy, "getBlurConfig") }.getOrNull()
            val entry = lockscreenCapsuleCache.getOrPut(drawable) {
                AutoBlurEntry(
                    AutoBlurKind.LOCKSCREEN_CAPSULE,
                    WeakReference(host),
                    proxy,
                    config,
                    LockscreenPanelGlass.role,
                )
            }
            attachLockscreenCapsule(host, drawable, proxy, entry)
        } else {
            val settings = PanelSettings.read(host.context)
            val eff = settings.forFeature(LiquidGlassFeature.LOCKSCREEN)
            if (settings.enabled && settings.lockscreenLiquidGlass) {
                val optics = eff.effectiveOpticalParams(settings.glassStyle)
                stripDirectBlurNativeEffects(drawable, optics.blurRadius)
                val night = settings.isNight(host.context)
                val tone = if (night) settings.liquidPanelDarkTone else settings.liquidPanelTone
                NativeLiquidGlass.attachDirectBlur(
                    host = host,
                    drawable = drawable,
                    role = LockscreenPanelGlass.role,
                    style = settings.glassStyle,
                    tone = tone,
                    highlightEnabled = true,
                    tintEnabled = settings.shadeGlassWhiteVeil,
                    dispersion = settings.dispersion,
                    opacityScale = eff.glassOpacityScale(),
                    opticalParams = optics,
                    scope = LiquidGlassScope.LOCKSCREEN,
                )
            } else if (NativeLiquidGlass.isDirectBlurTarget(drawable)) {
                NativeLiquidGlass.detachDrawable(drawable)
            }
        }
    }

    private fun attachLockscreenCapsule(host: View, drawable: Drawable, proxy: Any, entry: AutoBlurEntry) {
        val settings = PanelSettings.read(host.context)
        if (settings.enabled && settings.lockscreenLiquidGlass) {
            if (entry.lastSettings == settings && NativeLiquidGlass.isAttached(drawable)) return
            val night = settings.isNight(host.context)
            val tone = if (night) settings.liquidPanelDarkTone else settings.liquidPanelTone
            val eff = settings.forFeature(LiquidGlassFeature.LOCKSCREEN)
            if (NativeLiquidGlass.attachWithProxy(
                    host = host,
                    drawable = drawable,
                    proxy = proxy,
                    role = entry.role,
                    style = settings.glassStyle,
                    tone = tone,
                    highlightEnabled = true,
                    tintEnabled = settings.shadeGlassWhiteVeil,
                    manageConfig = true,
                    dispersion = settings.dispersion,
                    opacityScale = eff.glassOpacityScale(),
                    opticalParams = eff.effectiveOpticalParams(settings.glassStyle),
                    scope = LiquidGlassScope.LOCKSCREEN,
                )) {
                entry.lastSettings = settings
            }
        } else if (entry.lastSettings != null) {
            if (isFloatingHostRegistered(host)) {
                unregisterFloatingBlurHost(host)
            }
            entry.lastSettings = null
            NativeLiquidGlass.detachDrawable(drawable)
        }
    }

    fun syncPasswordDialKey(holder: Any, blurDrawable: Drawable) {
        val host = runCatching { Reflect.field(holder, "host") as? View }.getOrNull() ?: return
        val settings = PanelSettings.read(host.context)
        if (settings.enabled && settings.lockscreenLiquidGlass) {
            val eff = settings.forFeature(LiquidGlassFeature.LOCKSCREEN)
            val optics = eff.effectiveOpticalParams(settings.glassStyle)
            stripDirectBlurNativeEffects(blurDrawable, optics.blurRadius)
            val night = settings.isNight(host.context)
            val tone = if (night) settings.liquidSliderDarkTone else settings.liquidSliderTone
            if (NativeLiquidGlass.attachDirectBlur(
                    host = host,
                    drawable = blurDrawable,
                    role = LiquidGlassSurfaceRole.BUTTON,
                    style = settings.glassStyle,
                    tone = tone,
                    highlightEnabled = true,
                    tintEnabled = settings.shadeGlassWhiteVeil,
                    dispersion = settings.dispersion,
                    opacityScale = eff.glassOpacityScale(),
                    opticalParams = optics,
                    scope = LiquidGlassScope.LOCKSCREEN,
                )) {
                ensureMotionTracker(host, blurDrawable)
            }
        } else if (NativeLiquidGlass.isDirectBlurTarget(blurDrawable)) {
            removeMotionTracker(blurDrawable)
            NativeLiquidGlass.detachDrawable(blurDrawable)
        }
    }

    private fun directBlurFeature(host: View, entry: AffordanceBlurEntry): LiquidGlassFeature = when {
        isFluidCloudCardHost(host) -> LiquidGlassFeature.FLUID_CLOUD
        isFullScreenBannerHost(host) -> LiquidGlassFeature.HEADS_UP
        entry.scope == LiquidGlassScope.NOTIFICATION ->
            if (isLockscreenNotificationHost(host)) LiquidGlassFeature.LOCKSCREEN else LiquidGlassFeature.NOTIFICATION
        else -> LiquidGlassFeature.LOCKSCREEN
    }

    fun drawDirectBlur(drawable: Drawable, canvas: Canvas, drawOriginal: (Canvas) -> Unit): Boolean {
        if (NativeLiquidGlass.isDrawing()) return false
        if (!NativeLiquidGlass.isDirectBlurTarget(drawable)) {
            val entry = affordanceBlurCache.getOrPut(drawable) { classifyAffordanceBlur(drawable) }
            val host = entry.host?.get() ?: return false
            val settings = PanelSettings.read(host.context)
            val feature = directBlurFeature(host, entry)
            val enabled = settings.enabled && isFeatureEnabled(settings, feature)
            if (enabled) {
                val density = host.resources.displayMetrics.density.coerceAtLeast(1f)
                val boundsH = drawable.bounds.height()
                if (entry.scope == LiquidGlassScope.NOTIFICATION && entry.role == LiquidGlassSurfaceRole.PANEL &&
                    boundsH > 0 && boundsH < (44f * density).roundToInt()
                ) {
                    return false
                }
                if (entry.lastSettings != settings || !NativeLiquidGlass.isDirectBlurTarget(drawable)) {
                    val eff = settings.forFeature(feature)
                    val opticalParams = eff.effectiveOpticalParams(settings.glassStyle)
                    stripDirectBlurNativeEffects(drawable, opticalParams.blurRadius, host)
                    val night = settings.isNight(host.context)
                    val tone = if (entry.role == LiquidGlassSurfaceRole.PANEL) {
                        if (night) settings.liquidPanelDarkTone else settings.liquidPanelTone
                    } else {
                        if (night) settings.liquidSliderDarkTone else settings.liquidSliderTone
                    }
                    if (NativeLiquidGlass.attachDirectBlur(
                            host = host,
                            drawable = drawable,
                            role = entry.role,
                            style = settings.glassStyle,
                            tone = tone,
                            highlightEnabled = true,
                            tintEnabled = settings.shadeGlassWhiteVeil,
                            dispersion = settings.dispersion,
                            opacityScale = eff.glassOpacityScale(),
                            opticalParams = opticalParams,
                            scope = entry.scope,
                            radiusDp = settings.glassCornerRadiusDp,
                        )) {
                        entry.lastSettings = settings
                        entry.lastFeature = feature
                        if (entry.scope == LiquidGlassScope.NOTIFICATION) {
                            ensureMotionTracker(host, drawable)
                        }
                    }
                }
            } else {
                entry.lastSettings = null
                return false
            }
        } else {
            val entry = affordanceBlurCache[drawable]
            if (entry != null) {
                val host = entry.host?.get()
                if (host != null) {
                    val settings = PanelSettings.read(host.context)
                    val feature = directBlurFeature(host, entry)
                    val enabled = settings.enabled && isFeatureEnabled(settings, feature)
                    if (!enabled) {
                        entry.lastSettings = null
                        if (fluidCardBlurs.containsKey(host)) {
                            detachFluidCardBlur(host, restoreStockBackground = true)
                        } else {
                            removeMotionTracker(drawable)
                            NativeLiquidGlass.detachDrawable(drawable)
                        }
                        return false
                    } else if (entry.lastSettings != settings || entry.lastFeature != feature) {
                        val eff = settings.forFeature(feature)
                        val opticalParams = eff.effectiveOpticalParams(settings.glassStyle)
                        stripDirectBlurNativeEffects(drawable, opticalParams.blurRadius, host)
                        val night = settings.isNight(host.context)
                        val tone = if (entry.role == LiquidGlassSurfaceRole.PANEL) {
                            if (night) settings.liquidPanelDarkTone else settings.liquidPanelTone
                        } else {
                            if (night) settings.liquidSliderDarkTone else settings.liquidSliderTone
                        }
                        NativeLiquidGlass.attachDirectBlur(
                            host = host,
                            drawable = drawable,
                            role = entry.role,
                            style = settings.glassStyle,
                            tone = tone,
                            highlightEnabled = true,
                            tintEnabled = settings.shadeGlassWhiteVeil,
                            dispersion = settings.dispersion,
                            opacityScale = eff.glassOpacityScale(),
                            opticalParams = opticalParams,
                            scope = entry.scope,
                            radiusDp = settings.glassCornerRadiusDp,
                        )
                        entry.lastSettings = settings
                        entry.lastFeature = feature
                    }
                }
            }
        }
        val drawn = NativeLiquidGlass.draw(drawable, canvas, drawOriginal)
        if (drawn) {
            val entry = affordanceBlurCache[drawable]
            val host = entry?.host?.get()
            val settings = entry?.lastSettings
            if (host != null && settings != null && isFluidCloudCardHost(host)) {
                drawFluidCloudTopGradientIfNeeded(canvas, host, drawable, settings)
            }
        }
        return drawn
    }

    private fun drawFluidCloudTopGradientIfNeeded(
        canvas: Canvas,
        host: View,
        drawable: Drawable,
        settings: PanelSettings,
    ) {
        if (!settings.enabled || !settings.fluidCloudLiquidGlass || !settings.fluidCloudTopGradient) return
        val bounds = drawable.bounds
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 1f || h <= 1f) return
        val effectiveAlpha = ((drawable.alpha / 255f) * host.alpha).coerceIn(0f, 1f)
        if (effectiveAlpha <= 0.001f) return
        val top = bounds.top.toFloat()
        val bottom = bounds.bottom.toFloat()
        if (fluidTopGradientTop != top || fluidTopGradientBottom != bottom || fluidTopGradientPaint.shader == null) {
            fluidTopGradientPaint.shader = LinearGradient(
                0f,
                top,
                0f,
                bottom,
                fluidTopGradientColors,
                fluidTopGradientStops,
                Shader.TileMode.CLAMP,
            )
            fluidTopGradientTop = top
            fluidTopGradientBottom = bottom
        }
        fluidTopGradientPaint.alpha = (effectiveAlpha * 255f).roundToInt().coerceIn(0, 255)
        fluidTopGradientRect.set(bounds)
        val density = host.resources.displayMetrics.density.coerceAtLeast(1f)
        val radius = LiquidGlassParams.unifiedSystemUiCornerRadius(
            LiquidGlassSurfaceRole.PANEL,
            w,
            h,
            density,
            settings.glassCornerRadiusDp,
        ) ?: (min(w, h) * 0.5f)
        canvas.drawRoundRect(fluidTopGradientRect, radius, radius, fluidTopGradientPaint)
    }

    private fun classifyAffordanceBlur(drawable: Drawable): AffordanceBlurEntry {
        var cb: Drawable.Callback? = drawable.callback
        var hops = 0
        while (cb is Drawable && hops < 4) {
            cb = cb.callback
            hops++
        }
        val host = cb as? View ?: return AffordanceBlurEntry(null)
        val hostName = host.javaClass.name
        if (hostName == "com.oplus.keyguard.ui.base.widget.OplusLaunchableImageView" ||
            hostName == "com.oplus.systemui.keyguard.view.OplusLaunchableImageView") {
            return AffordanceBlurEntry(WeakReference(host), LiquidGlassScope.LOCKSCREEN, LockscreenPanelGlass.role)
        }
        if (isNotificationMenuButtonHost(host, drawable)) {
            return AffordanceBlurEntry(WeakReference(host), LiquidGlassScope.NOTIFICATION, LiquidGlassSurfaceRole.BUTTON)
        }
        if (isFluidCloudCardHost(host) || isFullScreenBannerHost(host)) {
            return AffordanceBlurEntry(WeakReference(host), LiquidGlassScope.NOTIFICATION, LiquidGlassSurfaceRole.PANEL)
        }
        return AffordanceBlurEntry(null)
    }

    private fun isNotificationMenuButtonHost(host: View, drawable: Drawable? = null): Boolean {
        val simple = host.javaClass.simpleName
        if (simple == "NotificationBackgroundView" || simple.contains("Scrim")) return false
        var cur: Any? = host
        var depth = 0
        var insideNotificationRow = false
        var hasMenuMarker = drawable?.javaClass?.simpleName == "MetaBallBlurDrawable"
        while (cur is View && depth < 6) {
            val name = cur.javaClass.name
            if (name.contains("NotificationBackgroundView")) return false
            if (name.contains("ExpandableNotificationRow")) {
                insideNotificationRow = true
                break
            }
            if (name.contains("NotificationMenu", ignoreCase = true) ||
                name.contains("MenuRow", ignoreCase = true) ||
                name.contains("MenuItem", ignoreCase = true) ||
                name.contains("SwipeMenu", ignoreCase = true) ||
                name.contains("AlphaOptimizedImageView")) {
                hasMenuMarker = true
            }
            if (!hasMenuMarker && cur.id != View.NO_ID) {
                val idName = runCatching { cur.resources.getResourceEntryName(cur.id) }.getOrNull()
                if (idName != null && (
                        idName.contains("menu", ignoreCase = true) ||
                            idName.contains("snooze", ignoreCase = true) ||
                            idName.contains("delete", ignoreCase = true) ||
                            idName.contains("settings", ignoreCase = true)
                        )) {
                    hasMenuMarker = true
                }
            }
            cur = cur.parent
            depth++
        }
        return insideNotificationRow && hasMenuMarker
    }

    private fun stripDirectBlurNativeEffects(
        blurDrawable: Drawable,
        targetRadius: Int,
        host: View? = null,
    ) {
        if (host?.javaClass?.simpleName == "OplusLaunchableImageView") {
            NativeLiquidGlass.refreshShortcutMaterial(blurDrawable)
        } else {
            NativeLiquidGlass.rememberDirectColor(blurDrawable)
        }
        runCatching { Reflect.call(blurDrawable, "setGradientStrokeLineParams", null) }
        runCatching { Reflect.call(blurDrawable, "setOpticsParams", null) }
        runCatching { Reflect.call(blurDrawable, "setInnerShadowParams", null) }
        runCatching { Reflect.call(blurDrawable, "setShaderBlendParams", ArrayList<Any>()) }
        runCatching {
            val blurParams = Reflect.call(blurDrawable, "getBlurParams")
            if (blurParams != null) {
                Reflect.call(blurParams, "setBlurRadius", targetRadius)
                runCatching { Reflect.call(blurDrawable, "setBlurParamsSync", blurParams) }
                    .onFailure { Reflect.call(blurDrawable, "setBlurParams", blurParams) }
            }
        }
    }

    private fun matchesNotificationControl(host: View): Boolean {
        if (isNotificationMenuButtonHost(host)) return true
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 6) {
            val name = cur.javaClass.name
            if (name.contains("Scrim") || excludedHostMarkers.any { name.contains(it) }) return false
            if (notificationControlPrefixes.any { name.startsWith(it) } ||
                name.contains("ClearAll", ignoreCase = true) ||
                name.contains("SimpleHeader", ignoreCase = true) ||
                name.contains("MediaCarousel", ignoreCase = true)) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun isCustomRowHost(host: View): Boolean {
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 4) {
            val name = cur.javaClass.name
            if (name.contains("OplusCustomRow") ||
                name.startsWith("com.oplus.systemui.statusbar.notification.customcard.")) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun isHeadsUpNotificationHost(host: View, ext: Any? = null): Boolean {
        val fromRow = if (ext != null) {
            runCatching {
                val entry = Reflect.fieldOrNull(ext, "entry") ?: return@runCatching false
                val row = Reflect.call(entry, "getRow") ?: return@runCatching false
                val rowEx = Reflect.fieldOrNull(row, "mRowEx") ?: return@runCatching false
                Reflect.call(rowEx, "isHeadsUpView") == true
            }.getOrDefault(false)
        } else false
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 10) {
            val name = cur.javaClass.name
            if (name.contains("HeadsUpLayout") ||
                name.startsWith("com.oplus.systemui.notification.headsup.")) {
                return true
            }
            if (fromRow && cur.javaClass.simpleName == "NotificationStackScrollLayout") {
                val mode = ext?.let { Reflect.fieldOrNull(it, "notificationBlurMode")?.toString() }
                return NotificationFeatureRouting.useHeadsUpRowFlag(true, mode)
            }
            cur = cur.parent
            depth++
        }
        return fromRow
    }

    private fun isFullScreenBannerHost(host: View): Boolean {
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 6) {
            val name = cur.javaClass.name
            if (name.contains("Scrim") || excludedHostMarkers.any { name.contains(it) }) return false
            if (name.startsWith("com.oplus.systemui.notification.interruption.fullscreenbanner.") ||
                name.contains("FullScreenBanner")) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun isFluidCloudCardHost(host: View): Boolean {
        if (fluidCardBlurs.containsKey(host)) return true
        val simple = host.javaClass.simpleName
        if (simple == "NotificationBackgroundView" || simple.contains("Scrim") || simple.contains("CapsuleEarView")) {
            return false
        }
        var cur: Any? = host
        var depth = 0
        var matched = false
        while (cur is View && depth < 8) {
            val name = cur.javaClass.name
            if (name.contains("Scrim") || excludedHostMarkers.any { name.contains(it) } ||
                name.contains("CapsuleEarView")) {
                return false
            }
            if (name.startsWith("com.oplus.systemui.plugins.seedling.") ||
                name.startsWith("com.oplus.systemui.plugins.shared.template.") ||
                name.startsWith("com.oplus.systemui.plugins.livealert.") ||
                name.startsWith("com.oplus.systemui.plugins.capsule.") ||
                name.startsWith("com.oplus.systemui.statusbar.seeding.") ||
                name.contains("PageBackgroundView") ||
                name.contains("MediaBackGroundView") ||
                name.contains("Seedling", ignoreCase = true) ||
                name.contains("LiveAlert", ignoreCase = true) ||
                name.contains("FluidCloud", ignoreCase = true)) {
                matched = true
            }
            cur = cur.parent
            depth++
        }
        if (!matched) return false
        val screenH = host.resources.displayMetrics.heightPixels
        if (host.height > 0 && screenH > 0 && host.height > (screenH * 0.85f).roundToInt()) {
            return false
        }
        return true
    }

    private fun isControlCenterSurfaceEnabled(settings: PanelSettings, host: View): Boolean {
        val names = ArrayList<String>(8)
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 8) {
            names.add(cur.javaClass.name)
            cur = cur.parent
            depth++
        }
        if (isGridSlider(host)) names.add("Slider")
        return ControlCenterGlassRouting.isEnabled(settings, ControlCenterGlassRouting.classify(names))
    }

    private fun isControlCenterHost(host: View): Boolean {
        var cur: Any? = host
        var depth = 0
        var matchedQs = false
        while (cur is View && depth < 7) {
            val name = cur.javaClass.name
            if (name.contains("SimpleHeader", ignoreCase = true)) return false
            if (!matchedQs && (GridViews.owns(cur) || controlCenterPrefixes.any { name.startsWith(it) })) {
                matchedQs = true
            }
            cur = cur.parent
            depth++
        }
        return matchedQs
    }

    private fun isLockscreenHost(host: View): Boolean {
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 7) {
            val name = cur.javaClass.name
            if (name.contains("Keyguard", ignoreCase = true) ||
                name.contains("Lockscreen", ignoreCase = true) ||
                name.contains("Capsule", ignoreCase = true) ||
                name.contains("Bouncer", ignoreCase = true) ||
                name.contains("PinKey", ignoreCase = true)
            ) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun isCompactMediaHost(host: View): Boolean {
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 6) {
            val name = cur.javaClass.name
            if (name.contains("MediaCarousel", ignoreCase = true) ||
                name.startsWith("com.oplus.systemui.media.controls.") ||
                name.startsWith("com.android.systemui.media.") ||
                name.startsWith("com.oplus.media.")) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun classifyAutoBlur(drawable: Drawable): AutoBlurEntry {
        val proxy = runCatching { Reflect.call(drawable, "getViewBlurProxy") }.getOrNull()
            ?: return AutoBlurEntry(AutoBlurKind.NONE, null, null, null, LiquidGlassSurfaceRole.PANEL)
        val config = runCatching { Reflect.call(proxy, "getBlurConfig") }.getOrNull()
        val host = runCatching { Reflect.call(proxy, "getView") as? View }.getOrNull()
            ?: return AutoBlurEntry(AutoBlurKind.NONE, null, null, null, LiquidGlassSurfaceRole.PANEL)
        checkPluginClassLoader(host)
        val isFullScreen = config != null &&
            runCatching { Reflect.field(config, "isFullScreen") as? Boolean }.getOrNull() == true
        if (isFullScreen) {
            if (host.javaClass.name.contains("Scrim") && !isFrontScrimView(host)) {
                return AutoBlurEntry(AutoBlurKind.SCRIM_BACKDROP, WeakReference(host), proxy, config, LiquidGlassSurfaceRole.PANEL)
            }
            return AutoBlurEntry(AutoBlurKind.NONE, null, null, null, LiquidGlassSurfaceRole.PANEL)
        }

        var matchedControlCenter = hasControlCenterCallback(drawable)
        var matchedNotifControl = false
        var current: Any? = host
        var depth = 0
        while (current is View && depth < 7) {
            val name = current.javaClass.name
            if (name.contains("Scrim") || excludedHostMarkers.any { name.contains(it) }) {
                return AutoBlurEntry(AutoBlurKind.NONE, null, null, null, LiquidGlassSurfaceRole.PANEL)
            }
            // Skip the inner circular icon switch inside 2x1 highlight tiles (WLAN / Bluetooth),
            // while keeping Liquid Glass on the outer 2x1 pill background itself.
            if (name.endsWith(".OplusQSIconView")) {
                return AutoBlurEntry(AutoBlurKind.NONE, null, null, null, LiquidGlassSurfaceRole.PANEL)
            }
            if (depth >= 1 && name.contains("HighlightTile", ignoreCase = true)) {
                val outerBg = runCatching { Reflect.call(current, "getBackgroundView") as? View }.getOrNull()
                if (outerBg != null && outerBg !== host) {
                    return AutoBlurEntry(AutoBlurKind.NONE, null, null, null, LiquidGlassSurfaceRole.PANEL)
                }
            }
            if (!matchedNotifControl && (notificationControlPrefixes.any { name.startsWith(it) } ||
                    name.contains("ClearAll", ignoreCase = true) ||
                    name.contains("SimpleHeader", ignoreCase = true))) {
                matchedNotifControl = true
            }
            if (!matchedControlCenter && (GridViews.owns(current) || controlCenterPrefixes.any { name.startsWith(it) })) {
                matchedControlCenter = true
            }
            current = current.parent
            depth++
        }
        if (matchedNotifControl || isFullScreenBannerHost(host) || isFluidCloudCardHost(host)) {
            val role = if (isCompactMediaHost(host) || isFullScreenBannerHost(host) || isFluidCloudCardHost(host)) {
                LiquidGlassSurfaceRole.PANEL
            } else {
                LiquidGlassSurfaceRole.BUTTON
            }
            return AutoBlurEntry(AutoBlurKind.NOTIFICATION_CONTROL, WeakReference(host), proxy, config, role)
        }
        if (!matchedControlCenter) {
            // Tiles of plug-ins carry shortened class names and lie deeper. Only the shade around them has a known name.
            matchedControlCenter = generateSequence(host.parent) { it.parent }
                .any { parent -> controlCenterPrefixes.any { parent.javaClass.name.startsWith(it) } }
        }
        if (!matchedControlCenter) {
            val parents = generateSequence(host as Any?) { (it as? View)?.parent }.take(5).joinToString(" < ") { it.javaClass.name }
            ModuleDebugLog.i("GlassSoundbar", "Blurred surface left stock: ${host.width}x${host.height} $parents")
            return AutoBlurEntry(AutoBlurKind.NONE, null, null, null, LiquidGlassSurfaceRole.PANEL)
        }

        val hostName = host.javaClass.name
        val isPanelHost = isMediaOrDialogHost(host)
        val role = when {
            isGridSlider(host) || hostName.contains("SeekBar", ignoreCase = true) ||
                hostName.contains("Slider", ignoreCase = true) -> LiquidGlassSurfaceRole.SLIDER_TRACK
            isPanelHost -> LiquidGlassSurfaceRole.PANEL
            hasControlCenterCallback(drawable) ||
                hostName.contains("Tile", ignoreCase = true) ||
                hostName.contains("Button", ignoreCase = true) -> LiquidGlassSurfaceRole.BUTTON
            else -> LiquidGlassSurfaceRole.PANEL
        }
        return AutoBlurEntry(AutoBlurKind.CONTROL_CENTER, WeakReference(host), proxy, config, role)
    }

    /** Asked for every surface in every frame, so the answer is kept for each class. */
    private val dialogClasses = java.util.Collections.synchronizedMap(WeakHashMap<Class<*>, Boolean>())

    private fun isDialogClass(name: String): Boolean =
        name.contains("ViewDialog") ||
            name.contains("QSDetail") ||
            name.contains("QsDetail") ||
            name.contains("DetailDialog") ||
            name.contains("SystemUiDialog") ||
            name.startsWith("com.oplus.systemui.viewdialog.") ||
            name.startsWith("com.oplus.systemui.common.dialog.")

    internal fun isSecondaryDialogHost(host: View): Boolean {
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 8) {
            if (dialogClasses.getOrPut(cur.javaClass) { isDialogClass(cur.javaClass.name) }) return true
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun isMediaOrDialogHost(host: View): Boolean {
        if (isSecondaryDialogHost(host)) return true
        var cur: Any? = host
        var depth = 0
        while (cur is View && depth < 8) {
            val name = cur.javaClass.name
            if (name.contains("MediaPanel", ignoreCase = true) ||
                name.contains("MediaViewHolder", ignoreCase = true) ||
                name.contains("MediaCarousel", ignoreCase = true) ||
                name.contains("MediaDetail", ignoreCase = true) ||
                name.startsWith("com.oplus.systemui.qs.media.")
            ) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun hasControlCenterCallback(drawable: Drawable): Boolean {
        var cb: Drawable.Callback? = drawable.callback
        var hops = 0
        while (cb is Drawable && hops < 5) {
            val name = cb.javaClass.simpleName
            if (controlCenterDrawableMarkers.any { name.contains(it) }) return true
            cb = cb.callback
            hops++
        }
        return false
    }
}
