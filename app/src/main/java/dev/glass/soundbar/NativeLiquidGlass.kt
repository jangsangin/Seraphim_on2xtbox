package dev.glass.soundbar

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.IdentityHashMap
import java.util.WeakHashMap
import kotlin.math.min

internal object LockscreenPanelGlass {
    val role = LiquidGlassSurfaceRole.PANEL
}

internal enum class LiquidGlassScope(val usesCapturedScrim: Boolean = false, val hasLightLabels: Boolean = false) {
    VOLUME,
    NOTIFICATION(usesCapturedScrim = true, hasLightLabels = true),
    CONTROL_CENTER(usesCapturedScrim = true, hasLightLabels = true),
    LOCKSCREEN(usesCapturedScrim = true, hasLightLabels = true),
    RECENTS(hasLightLabels = true),
    LAUNCHER(hasLightLabels = true),
}

/** Real-time AGSL optical renderer for SystemUI volume, notification, and control center surfaces (iOS 26 & iOS 27). */
internal object NativeLiquidGlass {
    private data class ShaderState(
        val style: LiquidGlassStyle,
        val role: LiquidGlassSurfaceRole,
        val scope: LiquidGlassScope,
        val w: Float,
        val h: Float,
        val radius: Float,
        val density: Float,
        val night: Boolean,
        val amount: Float,
        val tone: Float,
        val highlightEnabled: Boolean,
        val tintEnabled: Boolean,
        val dispersion: Float,
        val opacityScale: Float,
        val sampledTintArgb: Int = 0,
        val rimColorArgb: Int = 0,
        val opticalParams: GlassOpticalParams = GlassOpticalParams.DEFAULT,
        val glow: GlassGlow = GlassGlow.NONE,
        val scrim: Int = 0,
    )

    private class Renderer(
        val node: RenderNode = RenderNode("SoundbarLiquidGlass"),
    ) {
        var lastState: ShaderState? = null
        var backdropEffect: RenderEffect? = null
        fun obtainShader(style: LiquidGlassStyle): RuntimeShader? = obtainSharedShader(style)

        fun markFailed(style: LiquidGlassStyle) {
            lastState = null
            markSharedShaderFailed(style)
        }
    }

    private val shaderLock = Any()
    @Volatile private var sharedShader27: RuntimeShader? = null
    @Volatile private var failed27: Boolean = false

    private fun obtainSharedShader(style: LiquidGlassStyle): RuntimeShader? =
        if (failed27) null
        else sharedShader27 ?: synchronized(shaderLock) {
            if (failed27) null
            else sharedShader27 ?: runCatching { RuntimeShader(LiquidGlassIos27Shader) }
                .onFailure {
                    failed27 = true
                    ModuleDebugLog.e("GlassSoundbar", "iOS 27 shader compile failed", it)
                }.getOrNull()?.also { sharedShader27 = it }
        }

    private fun markSharedShaderFailed(style: LiquidGlassStyle) {
        synchronized(shaderLock) {
            failed27 = true
            sharedShader27 = null
        }
    }

    private var backdropShader: RuntimeShader? = null
    private var backdropShaderFailed = false

    private fun obtainBackdropShader(): RuntimeShader? {
        if (backdropShader == null && !backdropShaderFailed) {
            backdropShader = runCatching {
                RuntimeShader(LiquidGlassPlatformBackdropShader).apply {
                    // Stock materials start from identity; the ROM supplies the real values.
                    setFloatUniform("uMatrix", floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))
                    setFloatUniform("uMatrixParams", 1f, 1f, 0f, 0f)
                }
            }.onFailure {
                backdropShaderFailed = true
                ModuleDebugLog.e("GlassSoundbar", "Backdrop glass shader compile failed", it)
            }.getOrNull()
        }
        return backdropShader
    }

    fun prewarmShaders() {
        obtainSharedShader(LiquidGlassStyle.IOS27)
    }

    /**
     * Builds a hardware backdrop [RenderEffect] combining optional Gaussian blur with the
     * active iOS 27 AGSL Liquid Glass shader for views backed by
     * `OplusViewBackgroundRenderEffect.setBackgroundRenderEffect`.
     */
    fun createBackdropGlassEffect(
        host: View,
        width: Float,
        height: Float,
        radius: Float,
        density: Float,
        night: Boolean,
        settings: PanelSettings,
        progress: Float,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        role: LiquidGlassSurfaceRole = LiquidGlassSurfaceRole.BUTTON,
        scope: LiquidGlassScope = LiquidGlassScope.LAUNCHER,
    ): RenderEffect? {
        if (width <= 1f || height <= 1f || progress <= 0.01f) return null
        val style = settings.glassStyle
        val shader = obtainSharedShader(style) ?: return null
        val opticalParams = settings.effectiveOpticalParams(style)
        val clampedProgress = progress.coerceIn(0f, 1f)
        val target = SurfaceTarget(
            host = WeakReference(host),
            proxy = null,
            config = null,
            role = role,
            style = style,
            tone = settings.shadeOverlayTone,
            highlightEnabled = true,
            tintEnabled = settings.shadeGlassWhiteVeil,
            fixedRadius = radius,
            radiusDp = settings.glassCornerRadiusDp,
            manageConfig = false,
            dispersion = settings.dispersion,
            opacityScale = settings.glassOpacityScale(),
            scope = scope,
            opticalParams = opticalParams,
        )
        val sampledTintArgb = if (scope == LiquidGlassScope.LAUNCHER) {
            NativeLauncherGlass.materialColor(host).takeIf { it ushr 24 != 0 } ?: directTint(host, host.background)
        } else directTint(host, host.background)
        val mochiEffect = if (opticalParams.mochiEngine) {
            MochiGlassEngine.contentEffect(
                mochiSurface(target, width, height, radius, density, night, sampledTintArgb, clampedProgress).let {
                    // These pills often lie on a plain dark area, where perfectly clear glass disappears.
                    it.with(
                        look = it.look.copy(
                            clarity = it.look.clarity.coerceAtMost(0.35f),
                            brightness = it.look.brightness * 1.2f,
                            rim = it.look.rim * 1.5f,
                        ),
                    )
                },
            )
        } else null
        return runCatching {
            if (mochiEffect == null) bindIos27Shader(
                shader = shader,
                w = width,
                h = height,
                radius = radius,
                density = density,
                night = night,
                amount = clampedProgress,
                target = target,
                sampledTintArgb = sampledTintArgb,
            )
            val blurPx = opticalParams.blurRadius * clampedProgress
            val glassShaderEffect = mochiEffect ?: RenderEffect.createRuntimeShaderEffect(shader, "content")
            val hasOffset = kotlin.math.abs(offsetX) > 0.5f || kotlin.math.abs(offsetY) > 0.5f
            val blurEffect = if (blurPx >= 0.5f) {
                RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
            } else {
                null
            }
            val inputEffect = when {
                hasOffset && blurEffect != null -> RenderEffect.createOffsetEffect(-offsetX, -offsetY, blurEffect)
                hasOffset -> RenderEffect.createOffsetEffect(-offsetX, -offsetY)
                else -> blurEffect
            }
            val chained = if (inputEffect != null) {
                RenderEffect.createChainEffect(glassShaderEffect, inputEffect)
            } else {
                glassShaderEffect
            }
            if (hasOffset) {
                RenderEffect.createOffsetEffect(offsetX, offsetY, chained)
            } else {
                chained
            }
        }.onFailure { error ->
            ModuleDebugLog.w("GlassSoundbar", "Backdrop LiquidGlass RenderEffect build failed", error)
        }.getOrNull()
    }

    private class SavedConfig(
        val proxy: Any,
        val config: Any,
        val original: NativeSurfacePreset,
        val stroke: Any?,
        val optics: Any?,
        val innerShadow: Any?,
        val hasPlatformLight: Boolean,
        val preservePlatformMix: Boolean,
        var activePreset: NativeSurfacePreset,
    )

    private class SurfaceTarget(
        var host: WeakReference<View>,
        val proxy: Any?,
        val config: Any?,
        var role: LiquidGlassSurfaceRole,
        var style: LiquidGlassStyle,
        var tone: Float,
        var highlightEnabled: Boolean,
        var tintEnabled: Boolean,
        var fixedRadius: Float?,
        var radiusDp: Int,
        val manageConfig: Boolean,
        var dispersion: Float = PanelSettings.DEFAULT_DISPERSION,
        var opacityScale: Float = 1f,
        var scope: LiquidGlassScope = LiquidGlassScope.VOLUME,
        var opticalParams: GlassOpticalParams = GlassOpticalParams.DEFAULT,
        /** When the surface's own blur was last checked for materials that ColorOS put back. */
        var preparedAt: Long = 0L,
    )

    private const val PREPARE_INTERVAL_MS = 250L

    private val renderers = WeakHashMap<Drawable, Renderer>()
    private val savedConfigs = IdentityHashMap<Any, SavedConfig>()
    private val targets = WeakHashMap<Drawable, SurfaceTarget>()
    private val blurAmountMethods = IdentityHashMap<Class<*>, Method>()
    private val drawing = ThreadLocal<Boolean>()

    private fun readBlurAmount(proxy: Any): Float = runCatching {
        val method = blurAmountMethods.getOrPut(proxy.javaClass) {
            var type: Class<*>? = proxy.javaClass
            var found: Method? = null
            while (type != null && found == null) {
                found = type.declaredMethods.firstOrNull { it.name == "getBlurAmount" && it.parameterCount == 0 }
                type = type.superclass
            }
            checkNotNull(found) { "getBlurAmount missing on ${proxy.javaClass.name}" }.apply { isAccessible = true }
        }
        (method.invoke(proxy) as? Float)?.coerceIn(0f, 1f) ?: 1f
    }.getOrDefault(1f)

    fun originalPreset(config: Any): NativeSurfacePreset? = savedConfigs[config]?.original

    fun isAttached(drawable: Drawable): Boolean = targets.containsKey(drawable)

    internal fun matchesNotification(drawable: Drawable, host: View, proxy: Any): Boolean {
        val target = targets[drawable] ?: return false
        return target.scope == LiquidGlassScope.NOTIFICATION && target.host.get() === host &&
            target.proxy === proxy && target.config != null &&
            target.config === runCatching { Reflect.call(proxy, "getBlurConfig") }.getOrNull()
    }

    fun isDirectBlurTarget(drawable: Drawable): Boolean = targets[drawable]?.let { it.proxy == null } == true

    internal fun invalidateScope(scope: LiquidGlassScope) {
        targets.entries.forEach { (_, target) ->
            if (target.scope == scope) target.host.get()?.postInvalidateOnAnimation()
        }
    }

    /** Attached surfaces that belong to [root], for touch feedback. */
    internal fun touchSurfaces(root: View): List<GlassTouchEffects.Surface> = targets.entries.mapNotNull { (drawable, target) ->
        val host = target.host.get()?.takeIf { it.rootView === root } ?: return@mapNotNull null
        GlassTouchEffects.Surface(drawable, host, target.role, target.scope)
    }

    fun isDrawing(): Boolean = drawing.get() == true

    fun attachDirectBlur(
        host: View,
        drawable: Drawable,
        role: LiquidGlassSurfaceRole,
        style: LiquidGlassStyle,
        tone: Float,
        highlightEnabled: Boolean = true,
        tintEnabled: Boolean = true,
        fixedRadius: Float? = null,
        dispersion: Float = PanelSettings.DEFAULT_DISPERSION,
        opacityScale: Float = 1f,
        scope: LiquidGlassScope = LiquidGlassScope.LOCKSCREEN,
        radiusDp: Int = 0,
        opticalParams: GlassOpticalParams = GlassOpticalParams.DEFAULT,
    ): Boolean {
        val existing = targets[drawable]
        if (existing != null) {
            existing.host = WeakReference(host)
            existing.role = role
            existing.style = style
            existing.tone = tone
            existing.highlightEnabled = highlightEnabled
            existing.tintEnabled = tintEnabled
            existing.fixedRadius = fixedRadius
            existing.radiusDp = radiusDp
            existing.dispersion = dispersion
            existing.opacityScale = opacityScale
            existing.scope = scope
            existing.opticalParams = opticalParams
        } else {
            targets[drawable] = SurfaceTarget(
                host = WeakReference(host),
                proxy = null,
                config = null,
                role = role,
                style = style,
                tone = tone,
                highlightEnabled = highlightEnabled,
                tintEnabled = tintEnabled,
                fixedRadius = fixedRadius,
                radiusDp = radiusDp,
                manageConfig = false,
                dispersion = dispersion,
                opacityScale = opacityScale,
                scope = scope,
                opticalParams = opticalParams,
            )
        }
        renderers[drawable]?.lastState = null
        return true
    }

    fun attach(
        host: View,
        drawable: Drawable,
        role: LiquidGlassSurfaceRole,
        style: LiquidGlassStyle,
        tone: Float,
        highlightEnabled: Boolean,
        tintEnabled: Boolean = true,
        fixedRadius: Float? = null,
        manageConfig: Boolean = true,
        dispersion: Float = PanelSettings.DEFAULT_DISPERSION,
        opacityScale: Float = 1f,
        scope: LiquidGlassScope = LiquidGlassScope.VOLUME,
        opticalParams: GlassOpticalParams = GlassOpticalParams.DEFAULT,
    ): Boolean {
        if (drawable.javaClass.simpleName != "AutoBlurDrawable") return false
        val proxy = runCatching { Reflect.call(drawable, "getViewBlurProxy") }.getOrNull() ?: return false
        return attachWithProxy(
            host = host,
            drawable = drawable,
            proxy = proxy,
            role = role,
            style = style,
            tone = tone,
            highlightEnabled = highlightEnabled,
            tintEnabled = tintEnabled,
            fixedRadius = fixedRadius,
            manageConfig = manageConfig,
            dispersion = dispersion,
            opacityScale = opacityScale,
            scope = scope,
            opticalParams = opticalParams,
        )
    }

    fun attachWithProxy(
        host: View,
        drawable: Drawable,
        proxy: Any,
        role: LiquidGlassSurfaceRole,
        style: LiquidGlassStyle,
        tone: Float,
        highlightEnabled: Boolean,
        tintEnabled: Boolean = true,
        fixedRadius: Float? = null,
        manageConfig: Boolean = true,
        dispersion: Float = PanelSettings.DEFAULT_DISPERSION,
        opacityScale: Float = 1f,
        scope: LiquidGlassScope = LiquidGlassScope.VOLUME,
        radiusDp: Int = 0,
        opticalParams: GlassOpticalParams = GlassOpticalParams.DEFAULT,
    ): Boolean {
        return runCatching {
            val config = runCatching { Reflect.call(proxy, "getBlurConfig") }.getOrNull() ?: return@runCatching false
            val previous = targets[drawable]
            if (scope == LiquidGlassScope.NOTIFICATION && previous != null &&
                (previous.proxy !== proxy || previous.config !== config || previous.manageConfig != manageConfig)
            ) {
                detachDrawable(drawable)
            }
            if (manageConfig) {
                // Control Center normally draws the shared shade backdrop. Its own blur shows only while that is
                // missing, where the clear setting's few pixels would leave the home screen sharp inside the tiles.
                val keepStockBlur = scope == LiquidGlassScope.CONTROL_CENTER && !opticalParams.customBlur &&
                    !NativeSystemUiGlass.isSecondaryDialogHost(host)
                fun targetBlur(original: NativeSurfacePreset): Int =
                    if (keepStockBlur) maxOf(original.radius, opticalParams.blurRadius) else opticalParams.blurRadius
                // Preserve live platformMixConfig for Control Center & Notifications so:
                // 1) MixColorTileDrawable / MixColorPluginDrawable do not skip super.draw()
                // 2) Live active/inactive overlay colors can be sampled into uTint on every frame.
                val preservePlatformMix = scope != LiquidGlassScope.VOLUME
                val clearMix = if (preservePlatformMix) {
                    null
                } else {
                    clearMixConfig(proxy.javaClass.classLoader)
                }
                val saved = savedConfigs.getOrPut(config) {
                    val platformBlur = DeviceProfile.current == DeviceProfile.PLATFORM_BLUR
                    val stroke = if (platformBlur) runCatching { Reflect.call(config, "getGradientStrokeLineParam") }.getOrNull() else null
                    val optics = if (platformBlur) runCatching { Reflect.call(config, "getOpticsParams") }.getOrNull() else null
                    val innerShadow = if (platformBlur) runCatching { Reflect.call(config, "getInnerShadowParams") }.getOrNull() else null
                    val original = NativeSurfacePreset.capture(config)
                    SavedConfig(
                        proxy = proxy,
                        config = config,
                        original = original,
                        stroke = stroke,
                        optics = optics,
                        innerShadow = innerShadow,
                        hasPlatformLight = platformBlur,
                        preservePlatformMix = preservePlatformMix,
                        activePreset = original.liquidGlass(clearMix, targetBlur(original)),
                    )
                }
                saved.activePreset = saved.original.liquidGlass(clearMix, targetBlur(saved.original))
                if (applyLiquidConfig(saved)) {
                    Reflect.call(proxy, "applyBlurConfig")
                }
                clearProxyPlatformShader(proxy)
            }
            val existing = targets[drawable]
            if (existing != null) {
                existing.host = WeakReference(host)
                existing.role = role
                existing.style = style
                existing.tone = tone
                existing.highlightEnabled = highlightEnabled
                existing.tintEnabled = tintEnabled
                existing.fixedRadius = fixedRadius
                existing.radiusDp = radiusDp
                existing.dispersion = dispersion
                existing.opacityScale = opacityScale
                existing.scope = scope
                existing.opticalParams = opticalParams
            } else {
                targets[drawable] = SurfaceTarget(
                    host = WeakReference(host),
                    proxy = proxy,
                    config = config,
                    role = role,
                    style = style,
                    tone = tone,
                    highlightEnabled = highlightEnabled,
                    tintEnabled = tintEnabled,
                    fixedRadius = fixedRadius,
                    radiusDp = radiusDp,
                    manageConfig = manageConfig,
                    dispersion = dispersion,
                    opacityScale = opacityScale,
                    scope = scope,
                    opticalParams = opticalParams,
                )
            }
            renderers[drawable]?.lastState = null
            true
        }.onFailure { error ->
            ModuleDebugLog.e("GlassSoundbar", "LiquidGlass attach failed role=$role scope=$scope", error)
        }.getOrDefault(false)
    }

    fun attachSlider(slider: View, settings: PanelSettings) {
        val eff = settings.forFeature(LiquidGlassFeature.VOLUME_PANEL)
        val tintEnabled = eff.sliderTintEnabled()
        val tone = if (tintEnabled) eff.sliderToneFor(slider.context) else 0f
        val opacityScale = if (tintEnabled) {
            eff.sliderTintAlphaScale()
        } else {
            eff.glassOpacityScale()
        }
        val opticalParams = eff.effectiveOpticalParams(eff.glassStyle)
        findAutoBlurDrawable(slider)?.let { track ->
            attach(
                host = slider,
                drawable = track,
                role = LiquidGlassSurfaceRole.SLIDER_TRACK,
                style = settings.glassStyle,
                tone = tone,
                highlightEnabled = true,
                tintEnabled = tintEnabled,
                dispersion = settings.dispersion,
                opacityScale = opacityScale,
                opticalParams = opticalParams,
            )
        }
        if (DeviceProfile.current == DeviceProfile.PLATFORM_BLUR) {
            (Reflect.field(slider, "mProgressBlurDrawable") as? Drawable)?.let { progress ->
                attach(
                    host = slider,
                    drawable = progress,
                    role = LiquidGlassSurfaceRole.SLIDER_PROGRESS,
                    style = settings.glassStyle,
                    tone = tone,
                    highlightEnabled = true,
                    tintEnabled = tintEnabled,
                    dispersion = settings.dispersion,
                    opacityScale = opacityScale,
                    opticalParams = opticalParams,
                )
            }
        }
    }

    fun attachButton(button: View, settings: PanelSettings) {
        val drawable = findAutoBlurDrawable(button) ?: return
        val eff = settings.forFeature(LiquidGlassFeature.VOLUME_PANEL)
        val tintEnabled = eff.sliderTintEnabled()
        val tone = if (tintEnabled) eff.sliderToneFor(button.context) else 0f
        val opacityScale = if (tintEnabled) {
            eff.sliderTintAlphaScale()
        } else {
            eff.glassOpacityScale()
        }
        attach(
            host = button,
            drawable = drawable,
            role = LiquidGlassSurfaceRole.BUTTON,
            style = eff.glassStyle,
            tone = tone,
            highlightEnabled = true,
            tintEnabled = tintEnabled,
            dispersion = eff.dispersion,
            opacityScale = opacityScale,
            opticalParams = eff.effectiveOpticalParams(eff.glassStyle),
        )
    }

    fun attachCollapsedSurfaces(native: Any, settings: PanelSettings) {
        if (!settings.enabled || !settings.liquidGlassMaterial) {
            restoreAll()
            return
        }
        runCatching {
            val interactor = Reflect.field(native, "volumeInteractor")
            val adapter = Reflect.field(native, "volumeListAdapter")
            val rows = (listOfNotNull(interactor?.let { Reflect.call(it, "getActiveRow") }) +
                ((adapter?.let { Reflect.call(it, "getSideShowList") } as? List<*>) ?: emptyList<Any?>()))
                .filterNotNull()
                .distinct()
            rows.forEach { row ->
                (Reflect.call(row, "getSlider") as? View)?.let { attachSlider(it, settings) }
            }
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Collapsed slider LiquidGlass attach failed", it) }
        runCatching {
            (Reflect.field(native, "mMoreRowStreamLl") as? View)?.let { attachButton(it, settings) }
            (Reflect.field(native, "mAppVolumeAdjustFl") as? View)?.let { attachButton(it, settings) }
            NativeActions.actionFrames(native).forEach { attachButton(it, settings) }
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Collapsed stock button LiquidGlass attach failed", it) }
    }

    fun restoreAfterNativeRefresh(config: Any): Boolean {
        val saved = savedConfigs[config] ?: return false
        val stillManaged = targets.values.any { it.manageConfig && it.config === config }
        if (!stillManaged) return false
        return runCatching {
            val changed = applyLiquidConfig(saved)
            if (changed) {
                Reflect.call(saved.proxy, "applyBlurConfig")
            }
            clearProxyPlatformShader(saved.proxy)
            true
        }.onFailure { ModuleDebugLog.e("GlassSoundbar", "LiquidGlass refresh restore failed", it) }
            .getOrDefault(false)
    }

    private fun resolveCallbackView(drawable: Drawable): View? {
        var cb: Drawable.Callback? = drawable.callback
        var hops = 0
        while (cb is Drawable && hops < 6) {
            cb = cb.callback
            hops++
        }
        return cb as? View
    }

    fun draw(drawable: Drawable, canvas: Canvas, drawOriginal: (Canvas) -> Unit): Boolean {
        val host = targets[drawable]?.host?.get()
        if (host == null || !GlassLightField.reaches(host)) return drawSurface(drawable, canvas, drawOriginal)
        val fill = GlassLightField.beginFill(drawable, host, canvas)
        val drawn = try {
            drawSurface(drawable, canvas, drawOriginal)
        } finally {
            GlassLightField.endFill(drawable, canvas, fill)
        }
        if (drawn && canvas.isHardwareAccelerated) runCatching {
            val target = targets[drawable] ?: return@runCatching
            val radius = resolveRadius(
                target, host, drawable, drawable.bounds.width().toFloat(), drawable.bounds.height().toFloat(),
                host.resources.displayMetrics.density.coerceAtLeast(1f),
            )
            // The light has to follow the same corner as the glass below it.
            val corner = stockCorner(
                target, host, drawable, drawable.bounds.width().toFloat(), drawable.bounds.height().toFloat(), radius,
                host.resources.displayMetrics.density.coerceAtLeast(1f),
            )
            GlassLightField.drawOver(drawable, host, canvas, corner?.radius ?: radius, target.scope, target.role)
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Light spread draw failed", it) }
        return drawn
    }

    private fun drawSurface(drawable: Drawable, canvas: Canvas, drawOriginal: (Canvas) -> Unit): Boolean {
        var target = targets[drawable]
        if (target == null) {
            val callbackView = resolveCallbackView(drawable)
            if (callbackView != null && callbackView.javaClass.name == "com.oplus.systemui.volume.OplusVolumeSeekBar") {
                val settings = PanelSettings.read(callbackView.context)
                if (settings.enabled && settings.liquidGlassMaterial) {
                    attachSlider(callbackView, settings)
                    target = targets[drawable]
                }
            }
        }
        target ?: return false
        val host = target.host.get() ?: return false
        val bounds = drawable.bounds
        if (!canvas.isHardwareAccelerated || bounds.width() <= 1 || bounds.height() <= 1) {
            return false
        }
        val inShade = target.scope == LiquidGlassScope.CONTROL_CENTER || target.scope == LiquidGlassScope.NOTIFICATION
        // Which part of a slider this is shows only in the order of drawing, so ask before anything is skipped.
        if (inShade) NativeSystemUiGlass.isGridSliderFill(host, drawable)
        if (inShade && NativeSystemUiGlass.skipsOffScreen(drawable, host)) return true
        val checked: SurfaceTarget = target
        val targetProxy = target.proxy
        val targetConfig = target.config
        // ColorOS may have put its own material back. That only shows in the surface's own blur, so a surface that
        // looks into the shared backdrop does not need the check in every frame that moves.
        var prepared = false
        fun prepareOwnBlur() {
            if (prepared) return
            prepared = true
            checked.preparedAt = SystemClock.uptimeMillis()
            if (checked.manageConfig && targetConfig != null && targetProxy != null) {
                savedConfigs[targetConfig]?.let { saved ->
                    if (applyLiquidConfig(saved)) {
                        runCatching { Reflect.call(targetProxy, "applyBlurConfig") }
                    }
                }
            }
            if (targetProxy != null) {
                clearProxyPlatformShader(targetProxy)
            }
        }
        if (!inShade || !NativeSystemUiGlass.isShadeBackdropShown() ||
            SystemClock.uptimeMillis() - target.preparedAt >= PREPARE_INTERVAL_MS
        ) prepareOwnBlur()
        val rawAmount = if (targetProxy != null) readBlurAmount(targetProxy) else host.alpha.coerceIn(0f, 1f)
        if (rawAmount <= 0.001f && target.role == LiquidGlassSurfaceRole.PANEL && target.scope == LiquidGlassScope.VOLUME) return true
        val amount = if (rawAmount <= 0.001f) 1f else rawAmount
        val renderer = renderers.getOrPut(drawable) { Renderer() }
        val shader = renderer.obtainShader(target.style) ?: return false

        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val density = host.resources.displayMetrics.density.coerceAtLeast(1f)
        val radius = resolveRadius(target, host, drawable, w, h, density)
        val bannerColor = if (target.scope == LiquidGlassScope.NOTIFICATION && targetProxy != null) {
            bannerPalettes[targetProxy]?.let { palette ->
                palette.liveColor(host).takeIf { it ushr 24 != 0 } ?: palette.color(host, targetProxy)
            } ?: 0
        } else 0
        val sampledTintArgb = if (bannerColor ushr 24 != 0) bannerColor else when (target.scope) {
            LiquidGlassScope.VOLUME -> 0
            LiquidGlassScope.LAUNCHER ->
                NativeLauncherGlass.overlayArgb(drawable, host).takeIf { it ushr 24 != 0 } ?: directTint(host, drawable)
            LiquidGlassScope.RECENTS ->
                NativeLauncherGlass.overlayArgb(drawable).takeIf { it ushr 24 != 0 } ?: directTint(host, drawable)
            else -> if (NativeSystemUiGlass.isGridSliderFill(host, drawable)) GRID_SLIDER_FILL
                else targetConfig?.let { sampleNativeOverlayArgb(it) }?.takeIf { it ushr 24 != 0 }
                ?: directTint(host, drawable)
        }
        if (target.opticalParams.mochiEngine) {
            val night = host.resources.configuration.isNightModeActive
            // ColorOS keeps these labels white in light mode as well, so one material serves both modes.
            // Pop-up banners are the exception: they choose light or dark text themselves.
            val lightLabels = target.scope.hasLightLabels && !NativeSystemUiGlass.isFloatingNotification(drawable)
            val volume = target.scope == LiquidGlassScope.VOLUME
            // The volume panel's labels and icons are white in light mode too, and a white veil there hides
            // the glass. This includes the round buttons under the bar.
            val glassNight = night || lightLabels || volume
            val volumeFill = volume && target.role == LiquidGlassSurfaceRole.SLIDER_PROGRESS
            // The volume panel's own tint sliders pass their opacity separately, as part of the tint.
            val veilLevel = if (volume && target.tintEnabled) 1f else MochiLook.veilLevel(
                target.opticalParams, target.opacityScale,
                LiquidGlassParams.ios27TintProfile(0.5f, glassNight, LiquidGlassSurfaceRole.PANEL).veilAlpha,
            )
            val corner = stockCorner(target, host, drawable, w, h, radius, density)
            val surface = MochiGlassEngine.Surface(
                width = w, height = h, radius = corner?.radius ?: radius, density = density, dark = glassNight,
                cornerWeight = corner?.exponent ?: 0f,
                // The clear-to-tinted slider: its lower half removes the veil, its upper half thickens it.
                thickness = veilLevel - 1f,
                look = mochiLook(target, veilLevel, glassNight).copy(film = if (night) target.opticalParams.mochiDarkTint else 0f),
                strength = target.opticalParams.mochiStrength,
                // Only the surface's own colour. The material brings its own veil.
                tint = when {
                    !volume -> systemUiGlassTint(
                        sampledTintArgb, target.scope, target.role, target.opacityScale,
                        whiteVeilEnabled = false, night = glassNight,
                    )
                    // The same milk glass as the sliders in the control center.
                    volumeFill -> floatArrayOf(1f, 1f, 1f, 0.96f)
                    target.tintEnabled -> LiquidGlassParams
                        .ios27Spec(target.role, glassNight, target.tone, true, target.opacityScale)
                        .let { floatArrayOf(it.tintR, it.tintG, it.tintB, it.tintAlpha.coerceIn(0f, 0.98f)) }
                    else -> floatArrayOf(0f, 0f, 0f, 0f)
                },
                amount = amount,
                glow = GlassTouchEffects.glowFor(drawable, glassNight),
                adaptive = target.opticalParams.mochiAdaptive,
                lightLabels = lightLabels,
                milky = !volume || volumeFill,
                // Both follow the shade. The lock screen has its own backdrop, which they know nothing about.
                tiltLight = target.opticalParams.mochiTiltLight && inShade,
                materialize = target.opticalParams.mochiMaterialize && inShade,
            )
            val drawn = MochiGlassEngine.draw(drawable, canvas, host, bounds, target.scope, surface) { own ->
                prepareOwnBlur()
                val previousDrawing = drawing.get()
                drawing.set(true)
                try {
                    drawOriginal(own)
                } finally {
                    drawing.set(previousDrawing)
                }
            }
            if (drawn) return true
        }
        prepareOwnBlur()
        // Only this engine colours the rim.
        val rimColorArgb = if (
            target.scope != LiquidGlassScope.VOLUME &&
            target.scope != LiquidGlassScope.LOCKSCREEN &&
            target.scope != LiquidGlassScope.RECENTS && target.scope != LiquidGlassScope.LAUNCHER
        ) {
            NativeSystemUiGlass.resolveMediaRimColor(host)
        } else 0
        return runCatching {
            val night = host.resources.configuration.isNightModeActive
            val node = renderer.node
            node.setPosition(bounds.left, bounds.top, bounds.right, bounds.bottom)
            val rec = node.beginRecording(bounds.width(), bounds.height())
            val previousDrawing = drawing.get()
            drawing.set(true)
            try {
                // Sample the same blurred backdrop for shade cards and tiles when available.
                val usedScrim = target.scope.usesCapturedScrim &&
                    NativeSystemUiGlass.drawCapturedScrimBackdrop(rec, host, bounds, target.scope)
                if (!usedScrim) {
                    if (target.scope == LiquidGlassScope.CONTROL_CENTER) NativeSystemUiGlass.recoverScrimBackdrop(host)
                    if (bounds.left != 0 || bounds.top != 0) {
                        rec.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
                    }
                    drawOriginal(rec)
                }
            } finally {
                drawing.set(previousDrawing)
                node.endRecording()
            }
            val state = ShaderState(
                style = target.style,
                role = target.role,
                scope = target.scope,
                w = w,
                h = h,
                radius = radius,
                density = density,
                night = night,
                amount = amount,
                tone = target.tone,
                highlightEnabled = target.highlightEnabled,
                tintEnabled = target.tintEnabled,
                dispersion = target.dispersion,
                opacityScale = target.opacityScale,
                sampledTintArgb = sampledTintArgb,
                rimColorArgb = rimColorArgb,
                opticalParams = target.opticalParams,
                glow = GlassTouchEffects.glowFor(drawable, night),
            )
            if (renderer.lastState != state) {
                if (target.scope == LiquidGlassScope.NOTIFICATION && android.util.Log.isLoggable("GlassNotif", android.util.Log.DEBUG)) {
                    android.util.Log.d("GlassNotif", "row=${System.identityHashCode(host)} config=${System.identityHashCode(targetConfig)} tint=${sampledTintArgb.toUInt().toString(16)} scale=${target.opacityScale} banner=${targetProxy?.let { bannerPalettes[it]?.lastProgress }}")
                }
                bindIos27Shader(
                    shader = shader,
                    w = w,
                    h = h,
                    radius = radius,
                    density = density,
                    night = night,
                    amount = amount,
                    target = target,
                    sampledTintArgb = sampledTintArgb,
                    rimColorArgb = rimColorArgb,
                    glow = state.glow,
                )
                node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
                renderer.lastState = state
            }
            canvas.drawRenderNode(node)
            true
        }.onFailure { error ->
            renderer.markFailed(target.style)
            ModuleDebugLog.e("GlassSoundbar", "LiquidGlass shader draw failed role=${target.role} style=${target.style}; falling back", error)
        }.getOrDefault(false)
    }

    /**
     * Glass for a node with a platform backdrop, applied as that node's backdrop effect. The same
     * instance is returned until its parameters change, so callers can detect a replaced effect.
     */
    fun backdropEffect(drawable: Drawable): RenderEffect? {
        val target = targets[drawable] ?: return null
        val host = target.host.get() ?: return null
        val w = drawable.bounds.width().toFloat()
        val h = drawable.bounds.height().toFloat()
        if (w <= 1f || h <= 1f) return null
        val renderer = renderers.getOrPut(drawable) { Renderer() }
        val shader = obtainBackdropShader() ?: return null
        val density = host.resources.displayMetrics.density.coerceAtLeast(1f)
        val state = ShaderState(
            style = target.style,
            role = target.role,
            scope = target.scope,
            w = w,
            h = h,
            radius = resolveRadius(target, host, drawable, w, h, density),
            density = density,
            night = host.resources.configuration.isNightModeActive,
            // The view and the node already apply their own alpha.
            amount = 1f,
            tone = target.tone,
            highlightEnabled = target.highlightEnabled,
            tintEnabled = target.tintEnabled,
            dispersion = target.dispersion,
            opacityScale = target.opacityScale,
            sampledTintArgb = NativeLauncherGlass.overlayArgb(drawable, host).takeIf { it ushr 24 != 0 }
                ?: directTint(host, drawable),
            opticalParams = target.opticalParams,
            scrim = if (target.scope == LiquidGlassScope.RECENTS) RecentsBackdrop.scrimArgb else 0,
        )
        renderer.backdropEffect?.let { current ->
            if (renderer.lastState == state) return current
        }
        if (target.opticalParams.mochiEngine) {
            mochiSurface(target, w, h, state.radius, density, state.night, state.sampledTintArgb, 1f)
                .let {
                    if (target.scope == LiquidGlassScope.RECENTS) {
                        // The clearest level shows what lies behind, as it does for folders in the app drawer.
                        val soft = it.look.blur ?: if (it.look.clarity > 0.95f) 2.5f else 10f
                        return@let it.copy(look = it.look.coveredBy(state.scrim).copy(blur = soft, softEdge = true))
                    }
                    if (target.scope != LiquidGlassScope.LAUNCHER) return@let it
                    // The app drawer dims and blurs the wallpaper around its folders. Match what lies around the glass.
                    val inDrawer = host.javaClass.simpleName == "OplusCategoryIconContainer"
                    var look = if (inDrawer) it.look.dimmedLikeDrawer(state.night) else it.look
                    if (inDrawer && look.blur == null && look.clarity > 0.95f) look = look.copy(blur = 2.5f, softEdge = true)
                    // Icons need no protection from a bright backdrop, and a darker folder would stand out.
                    it.copy(adaptive = false, look = look)
                }
                .let(MochiGlassEngine::backdropEffect)?.let { effect ->
                renderer.lastState = state
                renderer.backdropEffect = effect
                return effect
            }
        }
        bindIos27Shader(
            shader = shader,
            w = w,
            h = h,
            radius = state.radius,
            density = density,
            night = state.night,
            amount = state.amount,
            target = target,
            sampledTintArgb = state.sampledTintArgb,
        )
        // The ROM image is already blurred, and it must reach the shader without a chained effect.
        val effect = RenderEffect.createRuntimeShaderEffect(shader, PlatformBackdropInput)
        renderer.lastState = state
        renderer.backdropEffect = effect
        return effect
    }

    /** A launcher surface for the mochi engine. */
    private fun mochiSurface(
        target: SurfaceTarget, w: Float, h: Float, radius: Float, density: Float, night: Boolean,
        sampledTintArgb: Int, amount: Float,
    ): MochiGlassEngine.Surface {
        val glassNight = night || target.scope.hasLightLabels
        val veilLevel = MochiLook.veilLevel(
            target.opticalParams, target.opacityScale,
            LiquidGlassParams.ios27TintProfile(0.5f, glassNight, LiquidGlassSurfaceRole.PANEL).veilAlpha,
        )
        return MochiGlassEngine.Surface(
            width = w, height = h, radius = radius, density = density, dark = glassNight,
            thickness = veilLevel - 1f,
            strength = target.opticalParams.mochiStrength,
            look = mochiLook(target, veilLevel, glassNight).copy(film = if (night) target.opticalParams.mochiDarkTint else 0f),
            tint = systemUiGlassTint(
                sampledTintArgb, target.scope, target.role, target.opacityScale,
                whiteVeilEnabled = false, night = glassNight,
            ),
            amount = amount,
            glow = GlassGlow.NONE,
            adaptive = target.opticalParams.mochiAdaptive,
            lightLabels = true,
        )
    }

    /**
     * No dark scrim lies behind launcher surfaces, and their labels and icons have to stay readable. This is
     * part of the veil, so the clearest setting removes it as well.
     */
    private fun mochiLook(target: SurfaceTarget, veilLevel: Float, night: Boolean): MochiLook {
        val look = MochiLook.of(target.opticalParams, veilLevel)
        return when (target.scope) {
            LiquidGlassScope.RECENTS -> look.toned(1.35f, if (night) 0.78f else 0.88f)
            LiquidGlassScope.LAUNCHER -> look.toned(1.25f, if (night) 0.86f else 0.94f)
            else -> look
        }
    }

    private fun bindIos27Shader(
        shader: RuntimeShader,
        w: Float,
        h: Float,
        radius: Float,
        density: Float,
        night: Boolean,
        amount: Float,
        target: SurfaceTarget,
        sampledTintArgb: Int = 0,
        rimColorArgb: Int = 0,
        glow: GlassGlow = GlassGlow.NONE,
    ) {
        val spec = LiquidGlassParams.ios27Spec(target.role, night, target.tone, target.tintEnabled, target.opacityScale)
        val p = target.opticalParams
        val volumeTintOverride = target.scope == LiquidGlassScope.VOLUME &&
            (target.tintEnabled || target.role == LiquidGlassSurfaceRole.SLIDER_PROGRESS)
        val tierRole = if (target.scope == LiquidGlassScope.CONTROL_CENTER || target.scope == LiquidGlassScope.NOTIFICATION) {
            LiquidGlassSurfaceRole.PANEL
        } else {
            target.role
        }
        val tier = if (target.scope != LiquidGlassScope.VOLUME || !volumeTintOverride) {
            LiquidGlassParams.ios27TintProfile(target.opacityScale * 0.5f, night, tierRole)
        } else {
            null
        }
        val turns = LiquidGlassParams.menuRimTurns(w, h, radius)
        val shine = (if (rimColorArgb != 0) maxOf(spec.menuRimShine, 0.34f) else spec.menuRimShine) * p.rimScale
        shader.setFloatUniform("uSize", w, h)
        shader.setFloatUniform("uRadius", radius.coerceAtLeast(0f))
        shader.setFloatUniform("uDensity", density)
        shader.setFloatUniform("uRefractionPx", spec.refractionDp * density * p.refractionScale)
        shader.setFloatUniform("uBevelPx", spec.bevelDp * density * p.bevelScale)
        shader.setFloatUniform("uSaturation", p.effectiveSaturation)
        // AGSL multiplies the sampled RGB by this value. A gain of 1 preserves the wallpaper.
        shader.setFloatUniform("uBrightness", (spec.brightness * p.depthOrBrightness).coerceIn(0.6f, 1.5f))
        shader.setFloatUniform("uColorContrast", p.glowOrContrast.coerceIn(0f, 2f))
        var blackVeilAlpha = 0f
        if (target.scope != LiquidGlassScope.VOLUME) {
            val tint = systemUiGlassTint(
                sampledTintArgb = sampledTintArgb,
                scope = target.scope,
                role = target.role,
                opacityScale = target.opacityScale,
                whiteVeilEnabled = target.tintEnabled,
                night = night,
                style = LiquidGlassStyle.IOS27,
                opticalParams = p,
            )
            val finalAlpha = tint[3].coerceIn(0f, 0.98f)
            val isActiveControl = finalAlpha >= 0.75f
            // Preserve the sampled base under the veil and the 0.95/0.96 active states.
            if (target.tintEnabled && !p.customTint && !isActiveControl && tier?.blackVeilAlpha != null) {
                val light = p.resolvedTintAlpha(tier.veilAlpha)
                val black = p.resolvedTintAlpha(tier.blackVeilAlpha)
                val base = ((finalAlpha - light) / (1f - light)).coerceIn(0f, 1f)
                blackVeilAlpha = black + base * (1f - black)
            }
            shader.setFloatUniform("uTint", tint[0], tint[1], tint[2], finalAlpha)
            shader.setFloatUniform("uContrast", if (target.tintEnabled && !p.customTint && !isActiveControl) p.adaptiveTintContrast(night) else 0f)
        } else if (volumeTintOverride) {
            shader.setFloatUniform("uTint", spec.tintR, spec.tintG, spec.tintB, spec.tintAlpha.coerceIn(0f, 0.98f))
            shader.setFloatUniform("uContrast", spec.contrast)
        } else {
            val t = tier!!
            val alpha = p.resolvedTintAlpha(t.veilAlpha)
            shader.setFloatUniform("uTint", t.veilR, t.veilG, t.veilB, alpha.coerceIn(0f, 0.95f))
            shader.setFloatUniform("uContrast", p.adaptiveTintContrast(night))
        }
        // Shaders are reused across roles, including panels and volume controls.
        shader.setFloatUniform("uBlackVeilAlpha", blackVeilAlpha)
        shader.setFloatUniform("uRim", spec.rim * p.rimScale, spec.rimWidthDp * p.rimWidthScale, spec.rimTail, spec.rimFocus)
        shader.setFloatUniform("uRimAdded", spec.rimAdded * p.rimScale)
        shader.setFloatUniform("uHairline", spec.hairline * p.rimScale, spec.hairlineSide * p.rimScale)
        shader.setFloatUniform("uMenuRim", spec.menuRimSide * p.rimScale, spec.menuRimCorner * p.rimScale, spec.menuRimFlat * p.rimScale, spec.menuRimShine * p.rimScale)
        shader.setFloatUniform("uShineTurns0", turns[0], turns[1], turns[2], turns[3])
        shader.setFloatUniform("uShineTurns1", turns[4], turns[5], turns[6], turns[7])
        shader.setFloatUniform("uShineLit0", shine, shine * 0.68f, shine * 0.48f, shine * 0.38f)
        shader.setFloatUniform("uShineLit1", shine * 0.17f, shine * 0.07f, shine * 0.03f, 0f)
        shader.setFloatUniform("uHighlight", if (target.highlightEnabled) 1f else 0f)
        shader.setFloatUniform("uAmount", amount)
        shader.setFloatUniform(
            "uDispersion",
            LiquidGlassParams.effectiveDispersion(target.role, target.dispersion, p.dispersionScale),
        )
        bindRimColorUniform(shader, rimColorArgb)
        // The shared shader keeps old values, so both effects are always written.
        val corner = if (p.continuousCorners) LiquidGlassParams.continuousCorner(w, h, radius) else floatArrayOf(0f, 0f)
        shader.setFloatUniform("uCorner", corner[0], corner[1])
        shader.setFloatUniform("uTouch", glow.x, glow.y)
        shader.setFloatUniform("uGlow", glow.radius, glow.strength)
    }

    private fun bindRimColorUniform(shader: RuntimeShader, rimColorArgb: Int) {
        if (rimColorArgb == 0) {
            shader.setFloatUniform("uRimColor", 1f, 1f, 1f, 0f)
            return
        }
        val r = (((rimColorArgb ushr 16) and 0xFF) / 255f * 1.15f).coerceIn(0f, 1f)
        val g = (((rimColorArgb ushr 8) and 0xFF) / 255f * 1.15f).coerceIn(0f, 1f)
        val b = ((rimColorArgb and 0xFF) / 255f * 1.15f).coerceIn(0f, 1f)
        shader.setFloatUniform("uRimColor", r, g, b, 0.88f)
    }

    fun detachView(view: View) {
        val toRemove = targets.entries.filter { it.value.host.get() === view }.map { it.key }
        toRemove.forEach(::detachDrawable)
    }

    fun detachDrawable(drawable: Drawable) {
        savedDirectColors.remove(drawable)
        renderers.remove(drawable)?.node?.discardDisplayList()
        MochiGlassEngine.release(drawable)
        val removed = targets.remove(drawable) ?: return
        if (removed.manageConfig && removed.config != null) {
            val stillInUse = targets.values.any { it.manageConfig && it.config === removed.config }
            if (!stillInUse) {
                savedConfigs.remove(removed.config)?.let { restoreSavedConfig(it, drawable) }
            }
        }
        removed.host.get()?.invalidate()
    }

    fun discardDisplayLists() {
        MochiGlassEngine.discardDisplayLists()
        renderers.values.forEach {
            it.lastState = null
            it.node.discardDisplayList()
        }
    }

    fun restoreAll() = restoreScope(LiquidGlassScope.VOLUME)

    fun restoreScope(scope: LiquidGlassScope) {
        val toRemove = targets.entries.filter { it.value.scope == scope }.map { it.key }
        toRemove.forEach(::detachDrawable)
    }

    fun beforePlatformDraw(actual: Any): Boolean {
        if (drawing.get() != true) return false
        clearPlatformShader(actual)
        return true
    }

    internal fun clearProxyPlatformShader(proxy: Any) {
        if (DeviceProfile.current != DeviceProfile.PLATFORM_BLUR) return
        runCatching { Reflect.call(proxy, "getCachePlatformStaticBlurDrawable") }
            .getOrNull()
            ?.let(::clearPlatformShader)
    }

    /**
     * PlatformBlurDrawable.applyBlurConfig skips resetting BlurDrawable.enableShader
     * when switched to BlurMixConfig.None, leaving prior slider/progress dark mix
     * shaders active on DrawableShader. Clear both blend params and shader flag.
     */
    internal fun clearPlatformShader(actual: Any): Boolean = runCatching {
        val renderer = Reflect.call(actual, "getBlurDrawable") ?: return@runCatching false
        runCatching { Reflect.callOrNull(renderer, "setGradientStrokeLineParams", null) }
        runCatching { Reflect.callOrNull(renderer, "setInnerShadowParams", null) }
        if (Reflect.call(renderer, "getEnableShader") != true) return@runCatching false
        runCatching { Reflect.call(renderer, "setShaderBlendParams", ArrayList<Any>()) }
        Reflect.call(renderer, "setEnableBlurShader", false)
        true
    }.onFailure { error ->
        ModuleDebugLog.w("GlassSoundbar", "Failed to clear platform shader blend", error)
    }.getOrDefault(false)

    internal fun clearProxyBlendParamsOnly(proxy: Any) {
        if (DeviceProfile.current != DeviceProfile.PLATFORM_BLUR) return
        runCatching { Reflect.call(proxy, "getCachePlatformStaticBlurDrawable") }
            .getOrNull()
            ?.let(::clearPlatformBlendParamsOnly)
    }

    /** Clears only the shader tint array while preserving enableBlurShader so native edge light stays active. */
    internal fun clearPlatformBlendParamsOnly(actual: Any): Boolean = runCatching {
        val renderer = Reflect.call(actual, "getBlurDrawable") ?: return@runCatching false
        if (Reflect.call(renderer, "getEnableShader") != true) return@runCatching false
        Reflect.call(renderer, "setShaderBlendParams", ArrayList<Any>())
        true
    }.onFailure { error ->
        ModuleDebugLog.w("GlassSoundbar", "Failed to clear platform blend params", error)
    }.getOrDefault(false)

    private fun resolveRadius(
        target: SurfaceTarget,
        host: View,
        drawable: Drawable,
        width: Float,
        height: Float,
        density: Float,
    ): Float {
        if (target.scope == LiquidGlassScope.RECENTS) return min(width, height) * 0.5f
        if (target.scope == LiquidGlassScope.LAUNCHER) {
            return LiquidGlassParams.launcherCornerRadius(width, height, density, target.fixedRadius, target.radiusDp)
        }
        target.fixedRadius?.takeIf { it > 0f }?.let { return it.coerceAtMost(min(width, height) * 0.5f) }
        val capsule = min(width, height) * 0.5f
        if (target.scope == LiquidGlassScope.LOCKSCREEN) {
            return capsule
        }
        val targetConfig = target.config
        if (target.scope != LiquidGlassScope.VOLUME) {
            if (NativeSystemUiGlass.isSecondaryDialogHost(host) && targetConfig != null) {
                val animated = runCatching {
                    (Reflect.call(targetConfig, "getCornerRadius") as? Float)?.takeIf { it > 0f }
                }.getOrNull() ?: readConfigCornerRadius(targetConfig, drawable)
                if (animated != null && animated > 0f) {
                    return LiquidGlassParams.visibleCornerRadius(animated, readConfigCornerWeight(targetConfig, drawable), capsule)
                }
            } else {
                LiquidGlassParams.unifiedSystemUiCornerRadius(target.role, width, height, density, target.radiusDp)
                    ?.let { return it }
            }
        }
        val configRadius = targetConfig?.let { readConfigCornerRadius(it, drawable) }
        val dynamic = when (target.role) {
            LiquidGlassSurfaceRole.SLIDER_TRACK ->
                runCatching { Reflect.call(host, "getCurBackgroundRadius") as? Float }.getOrNull() ?: configRadius
            LiquidGlassSurfaceRole.SLIDER_PROGRESS ->
                runCatching { Reflect.field(host, "mCurProgressRadius") as? Float }.getOrNull() ?: configRadius
            LiquidGlassSurfaceRole.BUTTON -> configRadius
            LiquidGlassSurfaceRole.PANEL ->
                if (target.scope == LiquidGlassScope.VOLUME) capsule else configRadius
        }
        dynamic?.takeIf { it > 0f }?.let { return it.coerceAtMost(capsule) }
        return capsule
    }

    /** A corner as ColorOS draws it: radius and superellipse exponent. */
    private class StockCorner(val radius: Float, val exponent: Float)

    /**
     * The corner that the surface has without glass, so that switching the glass on does not change its outline.
     * Null keeps the glass's own corner: outside of SystemUI, and where the user chose a radius.
     */
    private fun stockCorner(
        target: SurfaceTarget, host: View, drawable: Drawable, width: Float, height: Float, radius: Float, density: Float,
    ): StockCorner? {
        when (target.scope) {
            LiquidGlassScope.RECENTS, LiquidGlassScope.LAUNCHER, LiquidGlassScope.LOCKSCREEN -> return null
            else -> if (target.radiusDp > 0) return null
        }
        val config = target.config
        // Dialogs grow out of a tile and blend their corner on the way. See visibleCornerRadius.
        if (NativeSystemUiGlass.isSecondaryDialogHost(host)) return null
        val capsule = min(width, height) * 0.5f
        val slider = target.role == LiquidGlassSurfaceRole.SLIDER_TRACK || target.role == LiquidGlassSurfaceRole.SLIDER_PROGRESS
        var source = "default"
        var own = radius
        val weight: Float? = when {
            // Measured on the stock card: 28 dp with weight 3, whatever the height.
            NativeSystemUiGlass.isNotificationCard(drawable) -> LiquidGlassParams.DEFAULT_CORNER_WEIGHT
            slider -> sliderCornerWeight(host, target.role)?.also { source = "slider" }
            else -> {
                val path = stockPath(drawable) ?: config?.let { runCatching { Reflect.callOrNull(it, "getPathProvider") }.getOrNull() }
                val pathRadius = path?.let {
                    runCatching { (Reflect.callOrNull(it, "getCornerRadius", drawable) as? Number)?.toFloat() }.getOrNull()
                }?.takeIf { it > 0f && it.isFinite() }
                if (pathRadius != null) {
                    source = "path"
                    own = pathRadius.coerceAtMost(capsule)
                } else if (target.scope == LiquidGlassScope.CONTROL_CENTER) {
                    own = (LiquidGlassParams.STOCK_CONTROL_CENTER_RADIUS_DP * density).coerceAtMost(capsule)
                }
                path?.let { runCatching { (Reflect.callOrNull(it, "getCornerWeight", drawable) as? Number)?.toFloat() }.getOrNull() }
                    ?.takeIf { it > 0f && it.isFinite() }
            }
        }
        val exponent = LiquidGlassParams.stockCornerExponent(weight, own, width, height)
        if (reportedCorners.size < 40) {
            val report = "${target.scope} ${target.role} $source weight=$weight exponent=$exponent " +
                "radius=${own.toInt()} (glass ${radius.toInt()}) ${width.toInt()}x${height.toInt()}"
            if (reportedCorners.add(report)) ModuleDebugLog.i("GlassSoundbar", "Stock corner: $report")
        }
        return StockCorner(own, exponent)
    }

    private fun stockPath(drawable: Drawable): Any? =
        runCatching { Reflect.callOrNull(drawable, "getPathProvider") }.getOrNull()

    /** The seek bar draws plain arcs unless its smooth corners are switched on. */
    private fun sliderCornerWeight(host: View, role: LiquidGlassSurfaceRole): Float? = runCatching {
        val smooth = Reflect.fieldOrNull(host, "mIsSupportSmoothRoundCorner") as? Boolean ?: return@runCatching null
        if (!smooth) return@runCatching 1f
        val field = if (role == LiquidGlassSurfaceRole.SLIDER_PROGRESS) "mProgressRoundCornerWeight" else "mBackgroundRoundCornerWeight"
        (Reflect.fieldOrNull(host, field) as? Number)?.toFloat()?.takeIf { it > 0f && it.isFinite() }
    }.getOrNull()

    private val reportedCorners = java.util.Collections.synchronizedSet(HashSet<String>())
    private val reportedCornerWeights = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun readConfigCornerWeight(config: Any, drawable: Drawable): Float {
        val path = runCatching {
            Reflect.call(config, "getPathProvider")?.let { (Reflect.call(it, "getCornerWeight", drawable) as? Number)?.toFloat() }
        }.getOrNull()?.takeIf { it > 0f }
        val stroke = if (path != null) null else runCatching {
            Reflect.call(config, "getGradientStrokeCornerParam")?.let { (Reflect.call(it, "getWeight") as? Number)?.toFloat() }
        }.getOrNull()?.takeIf { it > 0f }
        val report = "path=$path stroke=$stroke"
        if (reportedCornerWeights.size < 12 && reportedCornerWeights.add(report)) {
            ModuleDebugLog.i("GlassSoundbar", "Card corner weight: $report")
        }
        return path ?: stroke ?: LiquidGlassParams.DEFAULT_CORNER_WEIGHT
    }

    /** The corner of a surface that has no glass. */
    internal fun stockRadius(host: View, config: Any?, drawable: Drawable, role: LiquidGlassSurfaceRole): Float {
        val capsule = min(drawable.bounds.width(), drawable.bounds.height()) * 0.5f
        val slider = if (role == LiquidGlassSurfaceRole.SLIDER_TRACK) {
            runCatching { Reflect.call(host, "getCurBackgroundRadius") as? Float }.getOrNull()?.takeIf { it > 0f }
        } else null
        return (slider ?: config?.let { readConfigCornerRadius(it, drawable) } ?: capsule).coerceAtMost(capsule)
    }

    private fun readConfigCornerRadius(config: Any, drawable: Drawable): Float? {
        runCatching {
            val provider = Reflect.call(config, "getPathProvider") ?: return@runCatching null
            (Reflect.call(provider, "getCornerRadius", drawable) as? Float)?.takeIf { it > 0f }
        }.getOrNull()?.let { return it }
        runCatching { (Reflect.call(config, "getCornerRadius") as? Float)?.takeIf { it > 0f } }
            .getOrNull()?.let { return it }
        runCatching {
            val cornerParam = Reflect.call(config, "getGradientStrokeCornerParam") ?: return@runCatching null
            (Reflect.call(cornerParam, "getRadius") as? Float)?.takeIf { it > 0f }
        }.getOrNull()?.let { return it }
        runCatching {
            (Reflect.call(config, "getCornerRadiusFloatArray") as? FloatArray)?.firstOrNull { it > 0f }
        }.getOrNull()?.let { return it }
        runCatching { (Reflect.call(config, "getLeftTopCornerRadius") as? Float)?.takeIf { it > 0f } }
            .getOrNull()?.let { return it }
        return null
    }

    private val colorReaders = mutableMapOf<Class<*>, Method?>()
    private val themeColor = ThreadLocal.withInitial { android.util.TypedValue() }

    private val savedDirectColors = WeakHashMap<Drawable, Int>()

    internal fun shortcutMaterial(layers: List<*>?): Int {
        // KeyguardClockBase puts the surface luminance first, followed by dodge and shadow.
        val first = layers?.firstOrNull() ?: return 0
        return (Reflect.fieldOrNull(first, "color") as? Int) ?: 0
    }

    internal fun refreshShortcutMaterial(drawable: Drawable): Boolean {
        val color = runCatching {
            val shader = Reflect.call(drawable, "getDrawableShader") ?: return false
            shortcutMaterial(Reflect.fieldOrNull(shader, "multiBlendParam") as? List<*>)
        }.getOrDefault(0)
        if (color ushr 24 == 0) return false
        savedDirectColors[drawable] = color
        return true
    }

    // BaseDrawable replaces multiBlendParam when the native shader is stripped.
    internal fun rememberDirectColor(drawable: Drawable, source: Drawable = drawable) {
        val color = drawableColor(source).takeIf { it ushr 24 != 0 } ?: postEffectColor(source)
        if (color ushr 24 != 0) savedDirectColors[drawable] = color
    }

    internal fun postEffectColor(drawable: Any): Int {
        val shader = runCatching { Reflect.call(drawable, "getDrawableShader") }.getOrNull()
        val layers = shader?.let { Reflect.fieldOrNull(it, "multiBlendParam") } as? List<*>
        val mixed = blendLayers(layers)
        if (mixed ushr 24 != 0) return mixed
        val param = runCatching { Reflect.call(drawable, "getDrawingParam") }.getOrNull()
        val blend = param?.let { runCatching { Reflect.call(it, "getBlendParam") }.getOrNull() }
        fun channel(key: String): Int = blend?.let {
            runCatching { Reflect.call(it, key) as Int }.getOrNull()
        } ?: 0
        val bg = compositeOver(channel("getBlendColorB"), channel("getBlendColorA"))
        val fg = compositeOver(channel("getFgBlendColorB"), channel("getFgBlendColorA"))
        val result = compositeOver(fg, bg)
        if (result ushr 24 != 0) return result
        return runCatching { Reflect.call(drawable, "getPlaceHolderColor") as Int }.getOrDefault(0)
    }

    internal fun blendLayers(layers: List<*>?): Int {
        var result = 0
        if (layers != null) for (layer in layers) {
            val color = layer?.let { Reflect.fieldOrNull(it, "color") } as? Int ?: continue
            result = compositeOver(color, result)
        }
        return result
    }

    private fun directTint(host: View, drawable: Drawable?): Int {
        if (drawable != null && host.javaClass.simpleName == "OplusLaunchableImageView" &&
            refreshShortcutMaterial(drawable)) {
            // The ROM can replace the layers on the same drawable after a state change.
            runCatching { Reflect.call(drawable, "setShaderBlendParams", ArrayList<Any>()) }
        }
        if (drawable != null) savedDirectColors[drawable]?.let { return it }
        host.backgroundTintList?.let {
            val color = it.getColorForState(host.drawableState, it.defaultColor)
            if (color ushr 24 != 0) return color
        }
        val color = drawableColor(drawable)
        if (color ushr 24 != 0) return color
        if (host.background !== drawable) {
            val background = drawableColor(host.background)
            if (background ushr 24 != 0) return background
        }
        // Theme colors give us RGB only. An opaque theme surface is not an active tile.
        val value = themeColor.get()!!
        val attr = if (host.isActivated) android.R.attr.colorAccent else android.R.attr.colorBackgroundFloating
        val rgb = if (host.context.theme.resolveAttribute(attr, value, true) &&
            value.type in android.util.TypedValue.TYPE_FIRST_COLOR_INT..android.util.TypedValue.TYPE_LAST_COLOR_INT
        ) value.data else return 0
        return (rgb and 0xffffff) or 0x01000000
    }
    internal fun drawableColor(drawable: Drawable?): Int {
        val d = drawable?.current ?: return 0
        if (d is android.graphics.drawable.ColorDrawable) return d.color
        if (d is android.graphics.drawable.GradientDrawable) {
            val colors = d.color ?: return 0
            return colors.getColorForState(d.state, colors.defaultColor)
        }
        val type = d.javaClass
        if (!colorReaders.containsKey(type)) {
            colorReaders[type] = runCatching {
                type.methods.filter { it.parameterCount == 0 && it.returnType == Int::class.javaPrimitiveType }
                    .let { methods -> methods.firstOrNull { it.name == "getBlurColor" }
                        ?: methods.firstOrNull { it.name == "getColor" } }
            }.getOrNull()
        }
        val reader = colorReaders[type] ?: return 0
        return runCatching { reader.invoke(d) as Int }.getOrDefault(0)
    }

    private val bannerPalettes = WeakHashMap<Any, BannerPalette>()

    fun refreshBannerLabel(drawable: Drawable, host: View) {
        val proxy = targets[drawable]?.proxy ?: return
        val palette = bannerPalettes[proxy] ?: return
        if (palette.labelChanged(host)) host.invalidate()
    }

    fun updateBannerProgress(proxy: Any, progress: Float) {
        val palette = bannerPalettes[proxy] ?: return
        if (!progress.isFinite()) return
        val next = progress.coerceIn(0f, 1f)
        if (palette.progress == next) return
        palette.progress = next
        (Reflect.call(proxy, "getView") as? View)?.postInvalidateOnAnimation()
    }

    fun trackBanner(proxy: Any, manager: Any?, active: Boolean) {
        if (!active || manager == null) {
            bannerPalettes.remove(proxy)
            return
        }
        runCatching {
            val config = Reflect.call(proxy, "getBlurConfig") ?: return
            val index = Reflect.call(config, "getCardType") as Int
            bannerPalettes.getOrPut(proxy) { BannerPalette(manager, index) }
        }.onFailure { bannerPalettes.remove(proxy) }
    }

    // Ask the same ROM resolver that selects the row's material and foreground.
    // Do not write the motion mix back into the replacement platform drawable.
    internal class BannerPalette(manager: Any, index: Int) {
        private val owner = WeakReference(manager)
        var progress: Float? = null
        var lastProgress: Float? = null
            private set
        private var sampledColor = 0
        private var label: WeakReference<android.widget.TextView>? = null

        private fun labelProgress(host: View): Float? {
            val row = host.parent as? View ?: return null
            val text = label?.get()?.takeIf { it.isShown && it.alpha > 0f } ?: findLabel(row)?.also {
                label = WeakReference(it)
            } ?: return null
            return bannerProgressForText(text.currentTextColor)
        }

        fun labelChanged(host: View): Boolean =
            progress == null && labelProgress(host)?.let { it != lastProgress } == true

        fun liveColor(host: View): Int = runCatching {
            val value = progress ?: labelProgress(host) ?: return 0
            if (lastProgress != value) {
                // The ROM's two blend layers aren't ordinary source-over colors.
                // Use its transition with system surface endpoints for our single veil.
                sampledColor = bannerSurface(
                    host.context.getColor(android.R.color.system_neutral1_50),
                    host.context.getColor(android.R.color.system_neutral1_900), value,
                )
                lastProgress = value
            }
            sampledColor
        }.getOrDefault(0)

        private fun findLabel(view: View): android.widget.TextView? {
            if (view.visibility != View.VISIBLE || view.alpha <= 0f) return null
            if (view is android.widget.TextView && view.text.isNotEmpty() && view.id != View.NO_ID) {
                if (view.id == android.R.id.title || view.id == android.R.id.text1 ||
                    runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull() in
                    setOf("text", "title", "notification_title", "notification_text")) return view
            }
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) {
                findLabel(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        private val resolver = manager.javaClass.declaredMethods.filter {
            it.name == "headsupCardMotionMixConfig" && it.parameterCount in 2..3
        }.maxBy { it.parameterCount }.apply { isAccessible = true }
        private val card = resolver.parameterTypes[0].enumConstants!![index]
        private var lastMode: Any? = null
        private var lastColor = 0

        fun color(host: Any, proxy: Any): Int = runCatching {
            val manager = owner.get() ?: return 0
            val mode = Reflect.call(manager, "resolveBlurMode", card, host, null) ?: return 0
            // New ROMs interpolate headsUpMixProgress even within one light/dark mode.
            if (resolver.parameterCount == 2 && mode === lastMode && lastColor ushr 24 != 0) return lastColor
            val mix = if (resolver.parameterCount == 3) resolver.invoke(manager, card, mode, proxy)
                else resolver.invoke(manager, card, mode)
            if (mix == null) return 0
            val layers = Reflect.call(mix, "getMixColor") ?: return 0
            lastColor = extractShaderParamArgb(layers)
            lastMode = mode
            lastColor
        }.getOrDefault(0)
    }

    internal fun bannerSurface(light: Int, dark: Int, progress: Float): Int {
        // ColorOS foreground progress goes from light text to dark text.
        val t = progress.coerceIn(0f, 1f)
        fun channel(shift: Int): Int {
            val a = (dark ushr shift) and 255
            val b = (light ushr shift) and 255
            return (a + (b - a) * t + 0.5f).toInt() shl shift
        }
        return 0xff000000.toInt() or channel(16) or channel(8) or channel(0)
    }

    internal fun bannerProgressForText(color: Int): Float {
        val luma = 0.2126f * ((color ushr 16) and 255) + 0.7152f * ((color ushr 8) and 255) +
            0.0722f * (color and 255)
        return if (luma >= 128f) 0f else 1f
    }

    private fun sampleNativeOverlayArgb(config: Any): Int {
        val original = savedConfigs[config]?.original
        val mix = if (savedConfigs[config]?.preservePlatformMix == false) original?.platformMix
            else runCatching { Reflect.call(config, "getPlatformMixConfig") }.getOrNull()
        if (mix != null) {
            val sampled = extractMixArgb(mix)
            if ((sampled ushr 24) > 0) return sampled
        }
        return original?.color ?: (runCatching { Reflect.call(config, "getBlurColor") as Int }.getOrDefault(0))
    }

    internal fun extractMixArgb(mix: Any): Int = runCatching {
        val fg = runCatching { Reflect.call(mix, "getForegroundShaderParam") }.getOrNull()?.let(::extractShaderParamArgb) ?: 0
        if ((fg ushr 24) > 0) return@runCatching fg
        val bg = runCatching { Reflect.call(mix, "getBackgroundShaderParam") }.getOrNull()?.let(::extractShaderParamArgb)
            ?: runCatching { Reflect.call(mix, "getMixColor") }.getOrNull()?.let(::extractShaderParamArgb)
            ?: 0
        if ((bg ushr 24) > 0) bg
        else (runCatching { Reflect.call(mix, "getPlaceHolderColor") as? Int }.getOrNull() ?: 0)
    }.getOrDefault(0)

    private fun extractShaderParamArgb(param: Any): Int {
        val top = runCatching { Reflect.call(param, "getTopLayerColor") as? Int }.getOrNull() ?: 0
        val bottom = runCatching { Reflect.call(param, "getBottomLayerColor") as? Int }.getOrNull() ?: 0
        return compositeOver(top, bottom)
    }

    internal fun compositeOver(src: Int, dst: Int): Int {
        val sa = ((src ushr 24) and 0xFF) / 255f
        val da = ((dst ushr 24) and 0xFF) / 255f
        if (sa <= 0.001f) return dst
        if (da <= 0.001f) return src
        val outA = sa + da * (1f - sa)
        if (outA <= 0.001f) return 0
        fun mixCh(shift: Int): Int {
            val sc = ((src ushr shift) and 0xFF) / 255f
            val dc = ((dst ushr shift) and 0xFF) / 255f
            val oc = (sc * sa + dc * da * (1f - sa)) / outA
            return (oc * 255f).toInt().coerceIn(0, 255) shl shift
        }
        return ((outA * 255f).toInt().coerceIn(0, 255) shl 24) or mixCh(16) or mixCh(8) or mixCh(0)
    }

    private fun nativeRgb(color: Int, fallback: FloatArray, alpha: Float): FloatArray {
        if (color ushr 24 != 0) {
            fallback[0] = ((color ushr 16) and 255) / 255f
            fallback[1] = ((color ushr 8) and 255) / 255f
            fallback[2] = (color and 255) / 255f
        }
        fallback[3] = alpha
        return fallback
    }

    /** The colour of a switched-on tile, which [systemUiGlassTint] turns into solid white. */
    private const val GRID_SLIDER_FILL = 0xFFE6E6E6.toInt()

    internal fun systemUiGlassTint(
        sampledTintArgb: Int,
        scope: LiquidGlassScope,
        role: LiquidGlassSurfaceRole,
        opacityScale: Float,
        whiteVeilEnabled: Boolean = false,
        night: Boolean = true,
        style: LiquidGlassStyle = LiquidGlassStyle.IOS27,
        opticalParams: GlassOpticalParams = GlassOpticalParams.DEFAULT,
    ): FloatArray {
        // Keep inactive tiles lightly tinted while boosting bright white
        // active Control Center buttons so ON vs OFF state reads clearly.
        val scale = opacityScale.coerceIn(0f, 2f)
        var a = 0f
        if (sampledTintArgb ushr 24 != 0) {
            val rawAlpha = ((sampledTintArgb ushr 24) and 0xFF) / 255f
            val r = ((sampledTintArgb ushr 16) and 0xFF) / 255f
            val g = ((sampledTintArgb ushr 8) and 0xFF) / 255f
            val b = (sampledTintArgb and 0xFF) / 255f
            val baseAlpha = (rawAlpha * 0.18f * scale).coerceIn(0f, 0.12f)
            if (scope == LiquidGlassScope.LOCKSCREEN) {
                val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val brightFactor = ((luma - 0.70f) / 0.20f).coerceIn(0f, 1f)
                val stateFactor = ((rawAlpha - 0.50f) / 0.45f).coerceIn(0f, 1f)
                val stateStrength = brightFactor * stateFactor
                a = baseAlpha + (0.95f - baseAlpha) * stateStrength
            } else if (scope == LiquidGlassScope.CONTROL_CENTER &&
                (role == LiquidGlassSurfaceRole.BUTTON ||
                    role == LiquidGlassSurfaceRole.SLIDER_TRACK ||
                    role == LiquidGlassSurfaceRole.SLIDER_PROGRESS)
            ) {
                val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                // ColorOS QS active tiles use #73E6E6E6 / #7DE6E6E6 over #40CCCCCC (luma ~0.88,
                // combined alpha ~0.59-0.62) with additive/screen blend, whereas inactive tiles stay
                // at luma <= 0.48. Only boost opacity in automatic mode.
                val brightFactor = ((luma - 0.62f) / 0.24f).coerceIn(0f, 1f)
                val alphaFactor = ((rawAlpha - 0.20f) / 0.20f).coerceIn(0f, 1f)
                val activeStrength = brightFactor * alphaFactor
                val activeAlpha = 0.96f
                a = baseAlpha + (activeAlpha - baseAlpha) * activeStrength
                if (activeStrength > 0.5f && (maxOf(r, g, b) - minOf(r, g, b)) < 0.12f) {
                    val outR = r + (1f - r) * activeStrength
                    val outG = g + (1f - g) * activeStrength
                    val outB = b + (1f - b) * activeStrength
                    return floatArrayOf(outR, outG, outB, a)
                }
            } else {
                a = baseAlpha
            }
        }
        if (whiteVeilEnabled && a < 0.75f) {
            val veilR: Float
            val veilG: Float
            val veilB: Float
            val veilA: Float
            if (style == LiquidGlassStyle.IOS27) {
                val effectiveRole = if (scope == LiquidGlassScope.CONTROL_CENTER || scope == LiquidGlassScope.NOTIFICATION) {
                    LiquidGlassSurfaceRole.PANEL
                } else {
                    role
                }
                val tier = LiquidGlassParams.ios27TintProfile(scale * 0.5f, night, effectiveRole)
                veilR = tier.veilR
                veilG = tier.veilG
                veilB = tier.veilB
                veilA = tier.veilAlpha
            } else if (scale > 0.01f || opticalParams.customTint) {
                val t = (scale * 0.5f).coerceIn(0f, 1f)
                val baseVeil = if (scope == LiquidGlassScope.CONTROL_CENTER || scope == LiquidGlassScope.NOTIFICATION) {
                    if (night) 0.13f else 0.25f
                } else when (role) {
                    LiquidGlassSurfaceRole.BUTTON,
                    LiquidGlassSurfaceRole.SLIDER_TRACK,
                    LiquidGlassSurfaceRole.SLIDER_PROGRESS -> if (night) 0.16f else 0.30f
                    LiquidGlassSurfaceRole.PANEL -> if (night) 0.13f else 0.25f
                }
                veilR = if (night) 0.13f else 0.985f
                veilG = veilR
                veilB = veilR
                veilA = (baseVeil * kotlin.math.sqrt(t.toDouble()).toFloat() * 1.45f).coerceIn(0f, 0.48f)
            } else {
                veilR = 0f
                veilG = 0f
                veilB = 0f
                veilA = 0f
            }
            val alpha = opticalParams.resolvedTintAlpha(veilA)
            val opacity = if (opticalParams.customTint) alpha else alpha + a * (1f - alpha)
            return nativeRgb(sampledTintArgb, floatArrayOf(veilR, veilG, veilB, opacity), opacity)
        }
        return nativeRgb(sampledTintArgb, FloatArray(4), a)
    }

    private fun applyLiquidConfig(saved: SavedConfig): Boolean {
        var changed = saved.activePreset.applyTo(saved.config, preservePlatformMix = saved.preservePlatformMix)
        if (saved.hasPlatformLight) {
            if (runCatching { Reflect.call(saved.config, "getGradientStrokeLineParam") }.getOrNull() != null) {
                runCatching { Reflect.call(saved.config, "setGradientStrokeLineParam", null) }
                changed = true
            }
            if (runCatching { Reflect.call(saved.config, "getOpticsParams") }.getOrNull() != null) {
                runCatching { Reflect.call(saved.config, "setOpticsParams", null) }
                changed = true
            }
            if (runCatching { Reflect.call(saved.config, "getInnerShadowParams") }.getOrNull() != null) {
                runCatching { Reflect.call(saved.config, "setInnerShadowParams", null) }
                changed = true
            }
        }
        return changed
    }

    private fun restoreSavedConfig(saved: SavedConfig, drawable: Drawable? = null) {
        runCatching {
            val liveMix = runCatching { Reflect.call(saved.config, "getPlatformMixConfig") }.getOrNull()
            saved.original.applyTo(saved.config, preservePlatformMix = saved.preservePlatformMix)
            if (saved.hasPlatformLight) {
                Reflect.call(saved.config, "setGradientStrokeLineParam", saved.stroke)
                Reflect.call(saved.config, "setOpticsParams", saved.optics)
                Reflect.call(saved.config, "setInnerShadowParams", saved.innerShadow)
            }
            val effectiveMix = if (saved.preservePlatformMix) liveMix else saved.original.platformMix
            // A recycled proxy now points at another config. Only restore the old data.
            if (saved.preservePlatformMix && Reflect.call(saved.proxy, "getBlurConfig") !== saved.config) return@runCatching
            val clearMix = clearMixConfig(saved.proxy.javaClass.classLoader)
            // clearPlatformShader() directly wiped BlurDrawable.shaderBlendParams and set
            // enableBlurShader=false while keeping config.platformMixConfig unchanged when
            // preservePlatformMix=true. Bounce platformMixConfig through None so
            // PlatformBlurDrawable.applyBlurConfig() rebuilds shaderBlendParams, stroke,
            // and inner shadow cleanly from the live mix config.
            if (saved.preservePlatformMix && clearMix != null && effectiveMix != null && effectiveMix !== clearMix) {
                runCatching {
                    Reflect.call(saved.config, "setPlatformMixConfig", clearMix)
                    Reflect.call(saved.proxy, "applyBlurConfig")
                    Reflect.call(saved.config, "setPlatformMixConfig", effectiveMix)
                }
            }
            restoreProxyPlatformShader(saved.proxy, drawable, enableShader = effectiveMix != null && effectiveMix !== clearMix)
            Reflect.call(saved.proxy, "applyBlurConfig")
            if (effectiveMix != null && effectiveMix !== clearMix) {
                restoreProxyPlatformShader(saved.proxy, drawable, enableShader = true)
            }
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "LiquidGlass config restore failed", it) }
    }

    private fun restoreProxyPlatformShader(proxy: Any, drawable: Drawable?, enableShader: Boolean) {
        if (DeviceProfile.current != DeviceProfile.PLATFORM_BLUR) return
        val candidates = LinkedHashSet<Any>()
        runCatching { Reflect.call(proxy, "getCachePlatformStaticBlurDrawable") }.getOrNull()?.let(candidates::add)
        if (drawable != null && drawable.javaClass.simpleName == "PlatformBlurDrawable") {
            candidates.add(drawable)
        }
        candidates.forEach { actual ->
            runCatching {
                val renderer = Reflect.call(actual, "getBlurDrawable") ?: return@runCatching
                if (enableShader) {
                    Reflect.call(renderer, "setEnableBlurShader", true)
                }
            }
        }
    }

    private fun findAutoBlurDrawable(view: View): Drawable? {
        val bg = view.background ?: return null
        if (bg.javaClass.simpleName == "AutoBlurDrawable") return bg
        return runCatching {
            val type = Class.forName(
                "com.oplus.systemui.volume.utils.material.OplusVolumeBlurDrawableFinder",
                false,
                view.javaClass.classLoader,
            )
            val finder = type.getField("INSTANCE").get(null)!!
            Reflect.call(finder, "findAutoBlurDrawable", bg) as? Drawable
        }.getOrNull()
    }

    internal fun clearMixConfig(loader: ClassLoader?): Any? = runCatching {
        Class.forName("com.oplusos.systemui.common.blurability.BlurMixConfig\$None", false, loader)
            .getField("INSTANCE")
            .get(null)
    }.getOrNull()
}
