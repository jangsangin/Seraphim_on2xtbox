package dev.glass.soundbar

import com.mi.onextbox.BuildConfig
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Applies AGSL Liquid Glass to ColorOS 17 OplusLauncher blur surfaces
 * (LayerBlurDrawable and RenderEffectDrawable: folders, big folders, dock, search, cards).
 */
internal object NativeLauncherGlass {
    // Keep the wallpaper as a child of the glass effect. Moving this child during
    // pre-draw updates the crop without re-recording the folder and all its icons.
    private class Entry(host: View, drawable: Drawable, layer: Boolean) :
        ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener, Runnable {
        val owner = WeakReference(host)
        private val surface = WeakReference(drawable)
        private val wallpaper = if (layer) RenderNode("SoundbarWallpaper") else null
        private val location = IntArray(2)
        private var recordedWidth = -1
        private var recordedHeight = -1
        private var left = Int.MIN_VALUE
        private var top = Int.MIN_VALUE
        private var observing = false
        private var visible = false
        private var pending = false
        private var retries = 0
        var lastSettings: PanelSettings? = null
        var lastFeature: LiquidGlassFeature? = null
        var lastRole: LiquidGlassSurfaceRole? = null
        var lastRadius: Float? = null
        var lastSmallFolder: Boolean = false
        var originalRenderEffect: RenderEffect? = null
        var hasOriginalRenderEffect: Boolean = false
        var appliedRenderEffect: RenderEffect? = null
        var appliedRenderBlurPx: Float = Float.NaN
        var backdropGlass: RenderEffect? = null
        var originalLayerBlurRadius: Int? = null
        var appliedLayerBlurRadius: Int = -1
        val type = field(drawable, "type") as? Int

        init {
            host.addOnAttachStateChangeListener(this)
            if (host.isAttachedToWindow) onViewAttachedToWindow(host)
        }

        override fun onViewAttachedToWindow(view: View) {
            view.viewTreeObserver.addOnPreDrawListener(this)
            observing = true
        }

        override fun onViewDetachedFromWindow(view: View) {
            observing = false
            view.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            if (wallpaper != null) {
                wallpaper.discardDisplayList()
                recordedWidth = -1
                recordedHeight = -1
            }
            cancel(view)
            visible = false
        }

        fun dispose() {
            val view = owner.get() ?: return
            view.removeOnAttachStateChangeListener(this)
            onViewDetachedFromWindow(view)
        }

        override fun onPreDraw(): Boolean {
            val view = owner.get() ?: return true
            val drawable = surface.get()
            if (drawable == null) {
                dispose()
                return true
            }
            if (wallpaper == null) {
                restoreGlassEffect(drawable)
                return true
            }
            val bounds = drawable.bounds
            if (BuildConfig.DEBUG && view.isShown) LauncherGlassDiagnostics.observe("frame", view, drawable)
            if (!view.isShown || bounds.isEmpty) {
                if (visible) cancel(view)
                visible = false
                return true
            }
            view.getLocationInSurface(location)
            val x = location[0] + bounds.left
            val y = location[1] + bounds.top
            val root = view.rootView
            if (x >= root.width || x + bounds.width() <= 0 || y >= root.height || y + bounds.height() <= 0) {
                if (visible) cancel(view)
                visible = false
                return true
            }
            moveCrop(x, y)
            if (!visible) {
                // The launcher can release its bitmap while the page is offscreen.
                visible = true
                cancel(view)
                retries = 0
                view.invalidate()
            }
            return true
        }

        /** The launcher can rebind its own effect without redrawing the folder. */
        private fun restoreGlassEffect(drawable: Drawable) {
            val glass = backdropGlass ?: return
            val current = field(drawable, "mRenderEffect") ?: return
            if (current === glass || field(drawable, "mIsRecycled") == true) return
            runCatching { bindBackdropEffect(drawable, glass) }
                .onFailure { ModuleDebugLog.w("GlassSoundbar", "Launcher backdrop glass restore failed", it) }
        }

        private fun moveCrop(x: Int, y: Int) {
            val node = wallpaper ?: return
            if (left == x && top == y) return
            left = x
            top = y
            node.translationX = -x.toFloat()
            node.translationY = -y.toFloat()
        }

        fun drawWallpaper(canvas: Canvas, view: View, bounds: Rect, source: Wallpaper?, alpha: Int) {
            val node = wallpaper ?: return
            val bitmap = source?.bitmap?.get()
            if (source == null || bitmap == null || bitmap.isRecycled) {
                canvas.drawColor(0x18FFFFFF)
                return
            }
            view.getLocationInSurface(location)
            moveCrop(location[0] + bounds.left, location[1] + bounds.top)
            val root = view.rootView
            val width = root.width.coerceAtLeast(1)
            val height = root.height.coerceAtLeast(1)
            ensureSharedWallpaperRecorded(bitmap, source, width, height)
            if (!node.hasDisplayList() || recordedWidth != width || recordedHeight != height) {
                node.setPosition(0, 0, width, height)
                val recording = node.beginRecording(width, height)
                try {
                    recording.drawRenderNode(sharedWallpaperNode)
                } finally {
                    node.endRecording()
                }
                recordedWidth = width
                recordedHeight = height
            }
            val targetAlpha = (alpha / 255f).coerceIn(0f, 1f)
            if (node.alpha != targetAlpha) {
                node.alpha = targetAlpha
            }
            canvas.drawRenderNode(node)
        }

        fun retryImmediate() {
            val view = owner.get() ?: return
            if (!observing || pending || retries >= 4) return
            retries++
            pending = true
            view.postOnAnimation(this)
        }

        fun retry() {
            val view = owner.get() ?: return
            if (!observing || pending || retries >= 6) return
            schedule(view, 16L shl retries++)
        }

        fun ready() {
            retries = 0
            if (pending) owner.get()?.let(::cancel)
        }

        private fun schedule(view: View, delay: Long) {
            pending = true
            view.postOnAnimationDelayed(this, delay)
        }

        private fun cancel(view: View) {
            if (pending) view.removeCallbacks(this)
            pending = false
        }

        override fun run() {
            pending = false
            val view = owner.get() ?: return
            val drawable = surface.get() ?: return
            if ((wallpaper != null && !visible) || !view.isAttachedToWindow || !view.isShown) return
            drawable.invalidateSelf()
        }
    }

    private val entries = WeakHashMap<Drawable, Entry>()
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fields = HashMap<Class<*>, MutableMap<String, Field?>>()
    private val sharedWallpaperNode = RenderNode("SoundbarSharedWallpaper")
    private var sharedWallpaperBitmap: WeakReference<Bitmap>? = null
    private val sharedWallpaperMatrix = Matrix()
    private var sharedWallpaperWidth = -1
    private var sharedWallpaperHeight = -1

    private fun ensureSharedWallpaperRecorded(bitmap: Bitmap, source: Wallpaper, width: Int, height: Int) {
        if (sharedWallpaperBitmap?.get() === bitmap &&
            sharedWallpaperNode.hasDisplayList() &&
            sharedWallpaperMatrix == source.toSurface &&
            sharedWallpaperWidth == width &&
            sharedWallpaperHeight == height
        ) {
            return
        }
        sharedWallpaperNode.setPosition(0, 0, width, height)
        val recording = sharedWallpaperNode.beginRecording(width, height)
        try {
            bitmapPaint.alpha = 255
            recording.drawBitmap(bitmap, source.toSurface, bitmapPaint)
        } finally {
            sharedWallpaperNode.endRecording()
        }
        sharedWallpaperBitmap = source.bitmap
        sharedWallpaperMatrix.set(source.toSurface)
        sharedWallpaperWidth = width
        sharedWallpaperHeight = height
    }

    private fun readBlurAlpha(drawable: Drawable, getter: String): Float {
        (field(drawable, "mBlurAlpha") as? Number)?.let { return it.toFloat() }
        return runCatching { Reflect.call(drawable, getter) as? Float }.getOrNull() ?: 1f
    }

    private val materialReaders = mutableMapOf<ClassLoader, Method?>()

    internal fun materialColor(host: View): Int = runCatching {
        val loader = host.javaClass.classLoader?.takeIf { host.javaClass.name.startsWith("com.android.launcher") }
            ?: host.context.classLoader
        if (!materialReaders.containsKey(loader)) {
            materialReaders[loader] = runCatching {
                Class.forName("com.android.launcher3.uioverrides.states.blurdrawable.BlurUtils", false, loader)
                    .getDeclaredMethod("getBlurColorParams", Context::class.java).apply { isAccessible = true }
            }.getOrNull()
        }
        // The one-argument ROM overload uses both uiMode and the current wallpaper brightness.
        val params = materialReaders[loader]?.invoke(null, host.context) ?: return 0
        val mix = Reflect.call(params, "getMixColor") as Int
        val blend = Reflect.call(params, "getBlendColor") as Int
        NativeLiquidGlass.compositeOver(mix, blend)
    }.getOrDefault(0)

    private fun isLightArgb(argb: Int): Boolean {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return (0.2126f * r + 0.7152f * g + 0.0722f * b) > 0.55f
    }

    internal fun overlayArgb(drawable: Drawable, desktop: View? = null): Int {
        // DirtyValue.get() consumes the dirty flag. Leave updates for the launcher.
        fun overrideColor(name: String): Int {
            val stored = field(drawable, name) ?: return 0
            return (stored as? Int) ?: (field(stored, "value") as? Int) ?: 0
        }
        val night = desktop != null &&
            (desktop.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        if (night) {
            val darkBlend = (field(drawable, "mDarkModeMultiBlendColor") as? Int) ?: 0
            if (darkBlend ushr 24 != 0) return darkBlend
        }
        val mix = overrideColor("mOverrideMixColor")
        val blend = overrideColor("mOverrideBlendColor")
        if (desktop != null) {
            val override = NativeLiquidGlass.compositeOver(mix, blend)
            if (override ushr 24 != 0 && (!night || !isLightArgb(override))) return override
            val material = materialColor(desktop)
            if (material ushr 24 != 0) return material
            if (override ushr 24 != 0 && !night) return override
        }
        if (mix ushr 24 != 0 && (!night || !isLightArgb(mix))) return mix
        if (blend ushr 24 != 0 && (!night || !isLightArgb(blend))) return blend
        val base = field(drawable, "mDefaultDrawable") as? Drawable
        val color = NativeLiquidGlass.drawableColor(base)
        if (color ushr 24 != 0 && (!night || !isLightArgb(color))) return color
        val inner = field(drawable, "mBlurDrawable") ?: return 0
        val readable = readableBlend.getOrPut(inner.javaClass) {
            inner.javaClass.methods.any { it.name == "getDrawingParam" }
        }
        val post = if (readable) NativeLiquidGlass.postEffectColor(inner) else 0
        return if (post ushr 24 != 0 && (!night || !isLightArgb(post))) post else 0
    }

    private val readableBlend = mutableMapOf<Class<*>, Boolean>()

    // Cache missing fields too, so draws don't throw inside the ROM's position lock.
    private fun field(target: Any, name: String): Any? {
        val cache = fields.getOrPut(target.javaClass) { HashMap() }
        if (!cache.containsKey(name)) {
            var type: Class<*>? = target.javaClass
            var found: Field? = null
            while (type != null && found == null) {
                found = type.declaredFields.firstOrNull { it.name == name }
                type = type.superclass
            }
            cache[name] = found?.apply { isAccessible = true }
        }
        return cache[name]?.get(target)
    }

    private val recentsClearClasses = setOf(
        "OplusClearAllPanelView",
        "OplusCleanStorageView",
        "OverviewActionsView",
    )
    private val recentsClearIds = setOf(
        "btn_clear",
        "oplus_clear_all_panel",
        "clear_and_clean_panel",
        "clean_storage_button",
        "overview_actions_view",
    )

    private fun isRecentsClearHost(view: View?): Boolean {
        var cur = view
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur.javaClass.simpleName in recentsClearClasses) return true
            if (cur.id != View.NO_ID) {
                val entryName = runCatching { cur.resources.getResourceEntryName(cur.id) }.getOrNull()
                if (entryName != null && entryName in recentsClearIds) return true
            }
            cur = cur.parent as? View
            depth++
        }
        return false
    }

    fun drawLayerBlur(drawable: Drawable, canvas: Canvas): Boolean {
        if (NativeLiquidGlass.isDrawing() || !canvas.isHardwareAccelerated) return false
        val bounds = drawable.bounds
        if (bounds.isEmpty || bounds.width() <= 0 || bounds.height() <= 0) return false
        val host = resolveHostView(drawable) ?: return false
        val context = host.context ?: resolveWeakContext(drawable) ?: return false
        val settings = PanelSettings.read(context)
        val feature = if (isRecentsClearHost(host)) LiquidGlassFeature.RECENTS else LiquidGlassFeature.LAUNCHER
        val featureEnabled = if (feature == LiquidGlassFeature.RECENTS) {
            settings.recentsLiquidGlass
        } else {
            settings.launcherLiquidGlass
        }
        if (!settings.enabled || !featureEnabled) {
            detachIfTracked(drawable)
            return false
        }
        val entry = track(host, drawable, layer = true)
        if (BuildConfig.DEBUG) LauncherGlassDiagnostics.observe("draw", host, drawable)
        val blurAlpha = readBlurAlpha(drawable, "getBlurAlpha")
        if (blurAlpha <= 0.01f || drawable.alpha <= 2) return false
        val blurDrawable = field(drawable, "mBlurDrawable") as? Drawable ?: return false

        val frame = readWallpaper(blurDrawable)
        if (frame == null) entry.retry() else entry.ready()
        val source = frame ?: lastWallpaper?.takeIf {
            it.rotation == host.display?.rotation && it.bitmap.get()?.isRecycled == false
        }
        if (frame != null) {
            frame.rotation = host.display?.rotation
            lastWallpaper = frame
        }

        attachOrUpdate(host, drawable, settings, bounds.width(), bounds.height(), feature)
        syncLayerBlurRadius(
            blurDrawable = blurDrawable,
            entry = entry,
            settings = settings,
            feature = feature,
        )

        // Keep the position listener on the real canvas. Only the registration pixel is
        // recorded, covered by glass. Never draw the launcher's default or tinted layers.
        val saved = canvas.save()
        try {
            val x = bounds.centerX()
            val y = bounds.centerY()
            canvas.clipRect(x, y, x + 1, y + 1)
            blurDrawable.draw(canvas)
        } finally {
            canvas.restoreToCount(saved)
        }
        return NativeLiquidGlass.draw(drawable, canvas) { targetCanvas ->
            targetCanvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            entry.drawWallpaper(targetCanvas, host, bounds, source, (drawable.alpha * blurAlpha).toInt().coerceIn(0, 255))
            if (feature == LiquidGlassFeature.RECENTS) {
                RecentsBackdrop.drawLayerOverlay(host, targetCanvas)
            }
        }
    }

    fun drawRenderEffectBlur(drawable: Drawable, canvas: Canvas, drawOriginal: (Canvas) -> Unit): Boolean {
        if (NativeLiquidGlass.isDrawing() || !canvas.isHardwareAccelerated) return false
        val bounds = drawable.bounds
        if (bounds.isEmpty || bounds.width() <= 0 || bounds.height() <= 0) return false
        val host = field(drawable, "view") as? View
            ?: resolveHostView(drawable)
            ?: return false
        val context = host.context ?: resolveWeakContext(drawable) ?: return false
        val settings = PanelSettings.read(context)
        val feature = if (isRecentsClearHost(host)) LiquidGlassFeature.RECENTS else LiquidGlassFeature.LAUNCHER
        val featureEnabled = if (feature == LiquidGlassFeature.RECENTS) {
            settings.recentsLiquidGlass
        } else {
            settings.launcherLiquidGlass
        }
        if (!settings.enabled || !featureEnabled) {
            detachIfTracked(drawable)
            return false
        }
        LauncherBackdropBlur.sync(settings)
        val entry = track(host, drawable, layer = false)
        if (BuildConfig.DEBUG) LauncherGlassDiagnostics.observe("draw", host, drawable)
        val blurAlpha = readBlurAlpha(drawable, "getMBlurAlpha")
        if (blurAlpha <= 0.01f || drawable.alpha <= 2) return false

        // recycle() clears the backdrop effect and can drop the display list when returning
        // to the home screen after a long idle period. Restore it synchronously on this frame
        // instead of stalling on a delayed retry or flashing stock blur.
        val blurNode = field(drawable, "mBlurNode") as? RenderNode
        val recycled = field(drawable, "mIsRecycled") == true
        if (recycled || blurNode?.hasDisplayList() == false) {
            restoreRecycledRenderEffect(drawable, blurNode, recycled)
            if (field(drawable, "mIsRecycled") == true || blurNode?.hasDisplayList() == false) {
                entry.retryImmediate()
                return false
            }
        }
        entry.ready()
        attachOrUpdate(host, drawable, settings, bounds.width(), bounds.height(), feature)
        if (blurNode != null) {
            // ColorOS maps one window-sized backdrop image onto the canvas the node is drawn into.
            // Inside a surface-sized effect layer the whole wallpaper is squeezed into the folder,
            // and the overview clear button, itself in a hardware layer, gets no backdrop at all,
            // so the glass has to be the node's own backdrop effect, drawn directly like stock.
            if (!syncBackdropGlass(drawable, entry)) return false
            canvas.drawRenderNode(blurNode)
            return true
        }
        syncRenderEffectBlur(
            drawable = drawable,
            entry = entry,
            settings = settings,
            feature = feature,
        )
        return NativeLiquidGlass.draw(drawable, canvas) { targetCanvas ->
            if (blurNode != null) {
                targetCanvas.drawRenderNode(blurNode)
            } else {
                drawOriginal(targetCanvas)
            }
        }
    }

    private fun restoreRecycledRenderEffect(drawable: Drawable, blurNode: RenderNode?, recycled: Boolean) {
        runCatching {
            val bounds = drawable.bounds
            if (blurNode != null && bounds.width() > 0 && bounds.height() > 0) {
                if (blurNode.width != bounds.width() || blurNode.height != bounds.height()) {
                    blurNode.setPosition(bounds)
                }
                if (!blurNode.hasDisplayList()) {
                    val rec = blurNode.beginRecording()
                    try {
                        (field(drawable, "emptyMatrix") as? Matrix)?.let(rec::setMatrix)
                    } finally {
                        blurNode.endRecording()
                    }
                }
            }
            if (recycled) {
                Reflect.call(drawable, "apply")
            } else if (blurNode != null) {
                val effect = field(drawable, "mRenderEffect")
                val mode = field(drawable, "mBackdropMode") as? Int ?: 1
                if (effect != null) {
                    Reflect.call(drawable, "setBackdropRenderEffect", effect, mode)
                } else {
                    Reflect.call(drawable, "apply")
                }
            }
        }
    }

    private fun track(host: View, drawable: Drawable, layer: Boolean): Entry {
        val current = entries[drawable]
        if (current?.owner?.get() === host) return current
        current?.dispose()
        return Entry(host, drawable, layer).also { entries[drawable] = it }
    }

    private fun attachOrUpdate(
        host: View,
        drawable: Drawable,
        settings: PanelSettings,
        width: Int,
        height: Int,
        feature: LiquidGlassFeature,
    ) {
        val entry = entries.getValue(drawable)
        val density = host.resources.displayMetrics.density.coerceAtLeast(1f)
        val shortDp = min(width, height) / density
        val recents = feature == LiquidGlassFeature.RECENTS
        val smallFolder = !recents && isSmallFolder(entry.type, drawable, width, height, shortDp, density)
        val role = if (recents) {
            LiquidGlassSurfaceRole.PANEL
        } else if (smallFolder && shortDp <= 72f) {
            LiquidGlassSurfaceRole.BUTTON
        } else if (entry.type == LiquidGlassParams.FOLDER_1X1 && shortDp > 72f) {
            LiquidGlassSurfaceRole.PANEL
        } else {
            LiquidGlassParams.launcherRole(entry.type, shortDp)
        }
        val nativeRadius = if (smallFolder && settings.glassCornerRadiusDp <= 0) {
            smallFolderRadius(drawable)
        } else {
            null
        }
        if (entry.lastSettings == settings && entry.lastFeature == feature && entry.lastRole == role &&
            entry.lastRadius == nativeRadius && entry.lastSmallFolder == smallFolder &&
            NativeLiquidGlass.isDirectBlurTarget(drawable)
        ) {
            return
        }
        val eff = settings.forFeature(feature)
        val opacityScale = eff.glassOpacityScale()
        NativeLiquidGlass.attachDirectBlur(
            host = host,
            drawable = drawable,
            role = role,
            style = settings.glassStyle,
            tone = if (recents) settings.recentsBackdropTone else settings.shadeOverlayTone,
            highlightEnabled = true,
            tintEnabled = settings.shadeGlassWhiteVeil,
            fixedRadius = nativeRadius,
            radiusDp = settings.glassCornerRadiusDp,
            dispersion = settings.dispersion,
            opacityScale = opacityScale,
            opticalParams = eff.effectiveOpticalParams(settings.glassStyle),
            scope = if (recents) LiquidGlassScope.RECENTS else LiquidGlassScope.LAUNCHER,
        )
        entry.lastSettings = settings
        entry.lastFeature = feature
        entry.lastRole = role
        entry.lastRadius = nativeRadius
        entry.lastSmallFolder = smallFolder
    }

    private fun isSmallFolder(
        type: Int?,
        drawable: Drawable,
        width: Int,
        height: Int,
        shortDp: Float,
        density: Float,
    ): Boolean {
        if (type == 15 || type == 16) return false
        if (type == LiquidGlassParams.FOLDER_1X1) return true
        val itemInfo = field(drawable, "mItemInfo")
        if (itemInfo != null) {
            val spanX = (field(itemInfo, "spanX") as? Number)?.toInt()
            val spanY = (field(itemInfo, "spanY") as? Number)?.toInt()
            if (spanX != null && spanY != null) return spanX == 1 && spanY == 1
        }
        return shortDp <= 72f && kotlin.math.abs(width - height) <= (12f * density)
    }

    private fun smallFolderRadius(drawable: Drawable): Float? {
        // LayerBlurDrawable stores a float. RenderEffectDrawable wraps it in DirtyValue;
        // read its value field directly (or peek()) without clearing its dirty flag.
        val stored = field(drawable, "mRadius")
        val direct = when (stored) {
            is Number -> stored.toFloat()
            null -> null
            else -> (field(stored, "value") as? Number)?.toFloat()
                ?: runCatching { (Reflect.call(stored, "peek") as? Number)?.toFloat() }.getOrNull()
        }
        if (direct != null && direct.isFinite() && direct > 0f) return direct
        val defaultDrawable = field(drawable, "mDefaultDrawable") ?: return null
        val fallback = (field(defaultDrawable, "mCornerRadius") as? Number)?.toFloat()
            ?: runCatching { (Reflect.call(defaultDrawable, "getCornerRadius") as? Number)?.toFloat() }.getOrNull()
        return fallback?.takeIf { it.isFinite() && it > 0f }
    }

    private class Wallpaper(val bitmap: WeakReference<Bitmap>, val toSurface: Matrix) {
        var rotation: Int? = null
    }

    private var lastWallpaper: Wallpaper? = null

    internal class WallpaperFieldLayout(
        val lockField: Field?,
        val holderField: Field,
        val imageField: Field?,
        val bitmapField: Field,
        val invalidFlagField: Field?,
        val matrixField: Field,
        val positionField: Field,
    )

    private val wallpaperLayouts = ConcurrentHashMap<Class<*>, WallpaperFieldLayout>()
    private val blurParamFields = ConcurrentHashMap<Class<*>, Field>()
    private val blurParamRadiusFields = ConcurrentHashMap<Class<*>, Field>()
    private val blurParamRadiusRegex = Regex("""(?:blurRadius|radius)\s*=\s*(-?\d+)""", RegexOption.IGNORE_CASE)

    private fun instanceFields(cls: Class<*>): List<Field> {
        val result = mutableListOf<Field>()
        var current: Class<*>? = cls
        while (current != null && current != Any::class.java) {
            for (f in current.declaredFields) {
                if (!Modifier.isStatic(f.modifiers)) {
                    f.isAccessible = true
                    result.add(f)
                }
            }
            current = current.superclass
        }
        return result
    }

    private fun findInstanceField(cls: Class<*>, name: String): Field? {
        var current: Class<*>? = cls
        while (current != null && current != Any::class.java) {
            try {
                return current.getDeclaredField(name).apply {
                    if (Modifier.isStatic(modifiers)) return null
                    isAccessible = true
                }
            } catch (_: NoSuchFieldException) {
                current = current.superclass
            }
        }
        return null
    }

    private fun isCandidateObjectType(type: Class<*>): Boolean {
        if (type.isPrimitive || type.isArray || type.isEnum || type == String::class.java) return false
        val name = type.name
        return !name.startsWith("java.") && !name.startsWith("android.") && !name.startsWith("kotlin.")
    }

    private fun findInvalidFlagField(imageClass: Class<*>): Field? {
        val boolFields = instanceFields(imageClass).filter {
            it.type == Boolean::class.javaPrimitiveType || it.type == java.lang.Boolean::class.java
        }
        return boolFields.firstOrNull { it.name == "b" }
            ?: boolFields.singleOrNull()
    }

    private fun tryKnownWallpaperLayout(
        target: Any,
        lockName: String,
        holderName: String,
        matrixName: String,
        positionName: String,
    ): WallpaperFieldLayout? {
        val cls = target.javaClass
        val matrixField = findInstanceField(cls, matrixName)?.takeIf { Matrix::class.java.isAssignableFrom(it.type) } ?: return null
        val positionField = findInstanceField(cls, positionName)?.takeIf { Rect::class.java.isAssignableFrom(it.type) } ?: return null
        val holderField = findInstanceField(cls, holderName) ?: return null
        val lockField = findInstanceField(cls, lockName)
        val holder = runCatching { holderField.get(target) }.getOrNull() ?: return null
        val imageField = findInstanceField(holder.javaClass, "a") ?: return null
        val image = runCatching { imageField.get(holder) }.getOrNull() ?: return null
        val bitmapField = findInstanceField(image.javaClass, "a")?.takeIf { Bitmap::class.java.isAssignableFrom(it.type) } ?: return null
        val invalidFlagField = findInstanceField(image.javaClass, "b")?.takeIf {
            it.type == Boolean::class.javaPrimitiveType || it.type == java.lang.Boolean::class.java
        }
        val bitmap = runCatching { bitmapField.get(image) as? Bitmap }.getOrNull() ?: return null
        val position = runCatching { positionField.get(target) as? Rect }.getOrNull() ?: return null
        if (bitmap.isRecycled || position.isEmpty) return null
        return WallpaperFieldLayout(
            lockField = lockField,
            holderField = holderField,
            imageField = imageField,
            bitmapField = bitmapField,
            invalidFlagField = invalidFlagField,
            matrixField = matrixField,
            positionField = positionField,
        )
    }

    internal fun resolveWallpaperLayout(target: Any, boundsToSkip: Rect? = null): WallpaperFieldLayout? {
        val cls = target.javaClass
        wallpaperLayouts[cls]?.let { return it }

        // Fast path for known ColorOS 17.6.4 (v/G/l/e) and 17.5.5 (q/B/k/d) layouts.
        val known = tryKnownWallpaperLayout(target, "v", "G", "l", "e")
            ?: tryKnownWallpaperLayout(target, "q", "B", "k", "d")
        if (known != null) {
            wallpaperLayouts[cls] = known
            ModuleDebugLog.i(
                "ColorGlass",
                "Launcher wallpaper layout matched known profile: cls=${cls.name} lock=${known.lockField?.name} holder=${known.holderField.name} matrix=${known.matrixField.name} pos=${known.positionField.name}",
            )
            return known
        }

        // Adaptive type-based scan for renamed/obfuscated ColorOS 17 builds.
        val fields = instanceFields(cls)
        val matrixFields = fields.filter { it.type == Matrix::class.java }
        val matrixField = matrixFields.firstOrNull { runCatching { it.get(target) != null }.getOrDefault(false) }
            ?: matrixFields.firstOrNull()
            ?: return null

        val rectFields = fields.filter { it.type == Rect::class.java }
        val positionField = rectFields.firstOrNull { f ->
            val r = runCatching { f.get(target) as? Rect }.getOrNull()
            r != null && r !== boundsToSkip && !r.isEmpty
        } ?: return null

        var foundHolder: Field? = null
        var foundImage: Field? = null
        var foundBitmap: Field? = null
        var foundInvalid: Field? = null

        outer@ for (f in fields) {
            if (!isCandidateObjectType(f.type)) continue
            val value = runCatching { f.get(target) }.getOrNull() ?: continue
            val valueFields = instanceFields(value.javaClass)

            // Case A (1-hop): holder directly contains a non-null Bitmap.
            val directBitmap = valueFields.firstOrNull { bf ->
                bf.type == Bitmap::class.java && runCatching {
                    val bmp = bf.get(value) as? Bitmap
                    bmp != null && !bmp.isRecycled
                }.getOrDefault(false)
            }
            if (directBitmap != null) {
                foundHolder = f
                foundImage = null
                foundBitmap = directBitmap
                foundInvalid = findInvalidFlagField(value.javaClass)
                break@outer
            }

            // Case B (2-hop): holder -> image -> Bitmap (ColorOS 17 LayerBlurDrawable layout).
            for (imgField in valueFields) {
                if (!isCandidateObjectType(imgField.type)) continue
                val image = runCatching { imgField.get(value) }.getOrNull() ?: continue
                val nestedBitmap = instanceFields(image.javaClass).firstOrNull { bf ->
                    bf.type == Bitmap::class.java && runCatching {
                        val bmp = bf.get(image) as? Bitmap
                        bmp != null && !bmp.isRecycled
                    }.getOrDefault(false)
                }
                if (nestedBitmap != null) {
                    foundHolder = f
                    foundImage = imgField
                    foundBitmap = nestedBitmap
                    foundInvalid = findInvalidFlagField(image.javaClass)
                    break@outer
                }
            }
        }
        val holderField = foundHolder ?: return null
        val bitmapField = foundBitmap ?: return null

        val lockField = fields.firstOrNull { (it.name == "v" || it.name == "q") && it.type == Any::class.java && runCatching { it.get(target) != null }.getOrDefault(false) }
            ?: fields.firstOrNull { it.type == Any::class.java && runCatching { it.get(target) != null }.getOrDefault(false) }

        return WallpaperFieldLayout(
            lockField = lockField,
            holderField = holderField,
            imageField = foundImage,
            bitmapField = bitmapField,
            invalidFlagField = foundInvalid,
            matrixField = matrixField,
            positionField = positionField,
        ).also { layout ->
            wallpaperLayouts[cls] = layout
            ModuleDebugLog.i(
                "ColorGlass",
                "Launcher wallpaper layout auto-discovered: cls=${cls.name} lock=${layout.lockField?.name} holder=${layout.holderField.name} image=${layout.imageField?.name} bmp=${layout.bitmapField.name} invalid=${layout.invalidFlagField?.name} matrix=${layout.matrixField.name} pos=${layout.positionField.name}",
            )
        }
    }

    private fun readWallpaper(blurDrawable: Drawable): Wallpaper? = runCatching {
        val layout = resolveWallpaperLayout(blurDrawable, blurDrawable.bounds) ?: return null
        val lock = layout.lockField?.let { runCatching { it.get(blurDrawable) }.getOrNull() } ?: blurDrawable
        synchronized(lock) {
            val holder = layout.holderField.get(blurDrawable) ?: return null
            val image = if (layout.imageField != null) layout.imageField.get(holder) ?: return null else holder
            if (layout.invalidFlagField?.get(image) == true) return null
            val bitmap = layout.bitmapField.get(image) as? Bitmap ?: return null
            if (bitmap.isRecycled) return null
            val matrix = layout.matrixField.get(blurDrawable) as? Matrix ?: return null
            val position = layout.positionField.get(blurDrawable) as? Rect ?: return null
            if (position.isEmpty) return null
            val bounds = blurDrawable.bounds
            if (bounds.isEmpty) return null
            val surface = Matrix(matrix)
            surface.postScale(position.width().toFloat() / bounds.width(), position.height().toFloat() / bounds.height())
            surface.postTranslate(position.left.toFloat(), position.top.toFloat())
            Wallpaper(WeakReference(bitmap), surface)
        }
    }.getOrNull()

    private val inInternalBackdropBind = ThreadLocal<Boolean>()

    private inline fun <T> withInternalBackdropBind(block: () -> T): T {
        val previous = inInternalBackdropBind.get() == true
        inInternalBackdropBind.set(true)
        return try {
            block()
        } finally {
            if (previous) inInternalBackdropBind.set(true) else inInternalBackdropBind.remove()
        }
    }

    /**
     * Intercepts launcher-initiated RenderEffectDrawable.setBackdropRenderEffect calls (such as
     * refreshAllCategoryEffectDrawableParam, updateBounds, apply, copy, and blend updates) so
     * stock blur never overwrites our Liquid Glass effect for even a single frame.
     */
    fun interceptBackdropRenderEffect(drawable: Drawable, incoming: RenderEffect): RenderEffect {
        if (inInternalBackdropBind.get() == true) return incoming
        val host = field(drawable, "view") as? View
            ?: resolveHostView(drawable)
            ?: entries[drawable]?.owner?.get()
            ?: return incoming
        val context = host.context ?: resolveWeakContext(drawable) ?: return incoming
        val settings = PanelSettings.read(context)
        val feature = if (isRecentsClearHost(host)) LiquidGlassFeature.RECENTS else LiquidGlassFeature.LAUNCHER
        val featureEnabled = if (feature == LiquidGlassFeature.RECENTS) {
            settings.recentsLiquidGlass
        } else {
            settings.launcherLiquidGlass
        }
        if (!settings.enabled || !featureEnabled) {
            detachTrackingOnly(drawable)
            return incoming
        }
        if (field(drawable, "mBlurNode") !is RenderNode) return incoming
        val entry = track(host, drawable, layer = false)
        if (incoming !== entry.backdropGlass) {
            entry.originalRenderEffect = incoming
            entry.hasOriginalRenderEffect = true
        }
        val bounds = drawable.bounds
        if (!bounds.isEmpty && bounds.width() > 1 && bounds.height() > 1) {
            attachOrUpdate(host, drawable, settings, bounds.width(), bounds.height(), feature)
            val glass = NativeLiquidGlass.backdropEffect(drawable)
            if (glass != null) {
                entry.backdropGlass = glass
                return glass
            }
        }
        return entry.backdropGlass ?: incoming
    }

    private fun detachTrackingOnly(drawable: Drawable) {
        val entry = entries.remove(drawable)
        entry?.dispose()
        if (entry != null || NativeLiquidGlass.isDirectBlurTarget(drawable)) {
            NativeLiquidGlass.detachDrawable(drawable)
        }
    }

    private fun detachIfTracked(drawable: Drawable) {
        val entry = entries.remove(drawable)
        if (entry != null) {
            if (entry.hasOriginalRenderEffect) {
                runCatching {
                    val mode = field(drawable, "mBackdropMode") as? Int ?: 1
                    withInternalBackdropBind {
                        Reflect.call(drawable, "setBackdropRenderEffect", entry.originalRenderEffect, mode)
                    }
                }
            }
            val originalRadius = entry.originalLayerBlurRadius
            if (originalRadius != null) {
                val blurDrawable = field(drawable, "mBlurDrawable") as? Drawable
                if (blurDrawable != null) {
                    applyLayerBlurRadius(blurDrawable, originalRadius)
                }
            }
            entry.dispose()
        }
        if (entry != null || NativeLiquidGlass.isDirectBlurTarget(drawable)) {
            NativeLiquidGlass.detachDrawable(drawable)
        }
    }

    fun refreshRecents() {
        entries.entries.toList().forEach { (drawable, entry) ->
            if (entry.lastFeature != LiquidGlassFeature.RECENTS) return@forEach
            drawable.invalidateSelf()
            entry.owner.get()?.invalidate()
        }
    }

    private fun bindBackdropEffect(drawable: Drawable, effect: RenderEffect) {
        val mode = field(drawable, "mBackdropMode") as? Int ?: 1
        withInternalBackdropBind {
            Reflect.call(drawable, "setBackdropRenderEffect", effect, mode)
        }
    }

    private fun syncBackdropGlass(drawable: Drawable, entry: Entry): Boolean = runCatching {
        val current = field(drawable, "mRenderEffect") as? RenderEffect
        if (!entry.hasOriginalRenderEffect) {
            entry.originalRenderEffect = current
            entry.hasOriginalRenderEffect = true
        }
        val glass = NativeLiquidGlass.backdropEffect(drawable) ?: return@runCatching false
        if (current !== glass) bindBackdropEffect(drawable, glass)
        entry.backdropGlass = glass
        true
    }.onFailure { ModuleDebugLog.w("GlassSoundbar", "Launcher backdrop glass failed", it) }.getOrDefault(false)

    private fun syncRenderEffectBlur(
        drawable: Drawable,
        entry: Entry,
        settings: PanelSettings,
        feature: LiquidGlassFeature,
    ) {
        runCatching {
            val currentEffect = field(drawable, "mRenderEffect") as? RenderEffect
            if (!entry.hasOriginalRenderEffect) {
                entry.originalRenderEffect = currentEffect
                entry.hasOriginalRenderEffect = true
            }
            val eff = settings.forFeature(feature)
            // In overview the backdrop has already been blurred by OplusDepthController.
            val normalizedPx = if (feature == LiquidGlassFeature.RECENTS) 0f else eff.effectiveOpticalParams(settings.glassStyle).blurRadius.toFloat()
            if (entry.appliedRenderBlurPx == normalizedPx && currentEffect === entry.appliedRenderEffect) {
                return
            }
            val nextEffect = if (normalizedPx == 0f) {
                RenderEffect.createOffsetEffect(0f, 0f)
            } else {
                RenderEffect.createBlurEffect(normalizedPx, normalizedPx, Shader.TileMode.CLAMP)
            }
            val mode = field(drawable, "mBackdropMode") as? Int ?: 1
            withInternalBackdropBind {
                Reflect.call(drawable, "setBackdropRenderEffect", nextEffect, mode)
            }
            entry.appliedRenderEffect = nextEffect
            entry.appliedRenderBlurPx = normalizedPx
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "RenderEffectDrawable blur radius sync failed", it) }
    }

    private fun findBlurParam(blurDrawable: Drawable): Any? {
        val cls = blurDrawable.javaClass
        blurParamFields[cls]?.let { cached ->
            val value = runCatching { cached.get(blurDrawable) }.getOrNull()
            if (value != null && value.toString().startsWith("BlurParam(")) return value
        }
        findInstanceField(cls, "H")?.let { f ->
            val value = runCatching { f.get(blurDrawable) }.getOrNull()
            if (value != null && value.toString().startsWith("BlurParam(")) {
                blurParamFields[cls] = f
                return value
            }
        }
        for (f in instanceFields(cls)) {
            if (f.type.isPrimitive || f.type == String::class.java) continue
            val value = runCatching { f.get(blurDrawable) }.getOrNull() ?: continue
            if (value.toString().startsWith("BlurParam(")) {
                blurParamFields[cls] = f
                return value
            }
        }
        return null
    }

    internal fun resolveBlurParamRadiusField(param: Any): Field? {
        val cls = param.javaClass
        blurParamRadiusFields[cls]?.let { return it }
        val intFields = instanceFields(cls).filter {
            it.type == Int::class.javaPrimitiveType || it.type == java.lang.Integer::class.java
        }
        if (intFields.isEmpty()) return null
        val parsed = blurParamRadiusRegex.find(param.toString())?.groupValues?.getOrNull(1)?.toIntOrNull()
        val matched = (if (parsed != null) {
            intFields.firstOrNull { (runCatching { it.get(param) as? Number }.getOrNull()?.toInt()) == parsed }
        } else null)
            ?: intFields.firstOrNull { it.name == "c" }
            ?: intFields.firstOrNull {
                val v = runCatching { it.get(param) as? Number }.getOrNull()?.toInt()
                v != null && v in 1..500
            }
            ?: intFields.first()
        blurParamRadiusFields[cls] = matched
        return matched
    }

    internal fun cloneBlurParamWithRadius(currentParam: Any, targetRadius: Int): Any? {
        val radiusField = resolveBlurParamRadiusField(currentParam) ?: return null
        val paramClass = currentParam.javaClass
        val ctor = paramClass.getDeclaredConstructor().apply { isAccessible = true }
        val cloned = ctor.newInstance()
        for (f in instanceFields(paramClass)) {
            f.set(cloned, f.get(currentParam))
        }
        if (radiusField.type == Int::class.javaPrimitiveType) {
            radiusField.setInt(cloned, targetRadius)
        } else {
            radiusField.set(cloned, targetRadius)
        }
        return cloned
    }

    private fun findBlurParamCommitMethod(target: Any, paramClass: Class<*>): Method? {
        var cls: Class<*>? = target.javaClass
        while (cls != null && cls != Any::class.java) {
            val found = cls.declaredMethods.firstOrNull { m ->
                m.parameterCount == 2 && m.parameterTypes[0].isAssignableFrom(paramClass)
            }
            if (found != null) {
                return found.apply { isAccessible = true }
            }
            cls = cls.superclass
        }
        return null
    }

    private fun syncLayerBlurRadius(
        blurDrawable: Drawable,
        entry: Entry,
        settings: PanelSettings,
        feature: LiquidGlassFeature,
    ) {
        val currentParam = findBlurParam(blurDrawable) ?: return
        val radiusField = resolveBlurParamRadiusField(currentParam) ?: return
        val currentRadius = (runCatching { radiusField.get(currentParam) as? Number }.getOrNull())?.toInt() ?: return
        if (entry.originalLayerBlurRadius == null) {
            entry.originalLayerBlurRadius = currentRadius
        }
        val eff = settings.forFeature(feature)
        val targetRadius = if (feature == LiquidGlassFeature.RECENTS) {
            RecentsBackdrop.radius(entry.originalLayerBlurRadius ?: currentRadius, RecentsBackdrop.scale(settings, true))
        } else eff.effectiveOpticalParams(settings.glassStyle).blurRadius
        if (entry.appliedLayerBlurRadius == targetRadius && currentRadius == targetRadius) {
            return
        }
        if (applyLayerBlurRadius(blurDrawable, targetRadius, currentParam)) {
            entry.appliedLayerBlurRadius = targetRadius
        }
    }

    private fun applyLayerBlurRadius(
        blurDrawable: Drawable,
        targetRadius: Int,
        knownParam: Any? = null,
    ): Boolean = runCatching {
        val currentParam = knownParam ?: findBlurParam(blurDrawable) ?: return@runCatching false
        val cloned = cloneBlurParamWithRadius(currentParam, targetRadius) ?: return@runCatching false
        val commit = findBlurParamCommitMethod(blurDrawable, currentParam.javaClass) ?: return@runCatching false
        commit.invoke(blurDrawable, cloned, null)
        true
    }.onFailure {
        ModuleDebugLog.w("GlassSoundbar", "LayerBlurDrawable blur radius sync failed", it)
    }.getOrDefault(false)

    private fun resolveHostView(drawable: Drawable): View? {
        var cb: Drawable.Callback? = drawable.callback
        var hops = 0
        while (cb is Drawable && hops < 4) {
            cb = cb.callback
            hops++
        }
        return cb as? View
    }

    private class DrawerButtonState(
        var progress: Float = 1f,
        var lastSettings: PanelSettings? = null,
        var lastRect: Rect = Rect(),
        var lastRadius: Float = -1f,
        var lastProgress: Float = -1f,
        var lastNight: Boolean? = null,
        var appliedEffect: RenderEffect? = null,
        var layoutListener: View.OnLayoutChangeListener? = null,
        var savedOutlineProvider: ViewOutlineProvider? = null,
        var savedClipToOutline: Boolean? = null,
        var isCategoryTab: Boolean = false,
    )

    private val drawerButtonStates = WeakHashMap<View, DrawerButtonState>()
    @Volatile private var setBackgroundRenderEffectMethod: Method? = null
    @Volatile private var setBackgroundRenderEffectResolved = false

    private val capsuleOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val w = view.width
            val h = view.height
            if (w > 0 && h > 0) {
                outline.setRoundRect(0, 0, w, h, min(w, h) * 0.5f)
            }
        }
    }

    fun isLauncherGlassEnabled(context: Context?): Boolean {
        if (context == null) return false
        val settings = PanelSettings.read(context)
        return settings.enabled && settings.launcherLiquidGlass
    }

    fun onAllAppsBlurProgress(view: View, progress: Float): Boolean {
        val context = view.context ?: return false
        val settings = PanelSettings.read(context)
        if (!settings.enabled || !settings.launcherLiquidGlass) {
            detachDrawerButton(view, clearEffect = false)
            return false
        }
        runCatching { Reflect.call(view, "setStrokeAlpha", 0f) }
        val state = drawerButtonStates.getOrPut(view) { DrawerButtonState(progress = progress) }
        state.progress = progress
        ensureDrawerLayoutListener(view, state)
        if (progress <= 0.01f) {
            if (state.lastProgress > 0.01f) {
                applyBackdropRenderEffect(view, null)
                state.appliedEffect = null
                state.lastProgress = 0f
            }
            return true
        }
        applyDrawerButtonEffect(view, state, settings)
        return true
    }

    fun syncCategoryTabGlass(view: View, force: Boolean = false) {
        val context = view.context ?: return
        val settings = PanelSettings.read(context)
        if (!settings.enabled || !settings.launcherLiquidGlass) {
            detachDrawerButton(view, clearEffect = true)
            return
        }
        val state = drawerButtonStates.getOrPut(view) { DrawerButtonState(progress = 1f, isCategoryTab = true) }
        state.isCategoryTab = true
        state.progress = 1f
        if (state.savedClipToOutline == null) {
            state.savedClipToOutline = view.clipToOutline
            state.savedOutlineProvider = view.outlineProvider
        }
        if (view.outlineProvider !== capsuleOutlineProvider) {
            view.outlineProvider = capsuleOutlineProvider
        }
        if (!view.clipToOutline) {
            view.clipToOutline = true
        }
        ensureDrawerLayoutListener(view, state)
        applyDrawerButtonEffect(view, state, settings, force = force)
    }

    private fun ensureDrawerLayoutListener(view: View, state: DrawerButtonState) {
        if (state.layoutListener != null) return
        val listener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val current = drawerButtonStates[v] ?: return@OnLayoutChangeListener
            val ctx = v.context ?: return@OnLayoutChangeListener
            val settings = PanelSettings.read(ctx)
            if (settings.enabled && settings.launcherLiquidGlass) {
                if (current.progress > 0.01f) {
                    applyDrawerButtonEffect(v, current, settings, force = current.isCategoryTab)
                }
            } else {
                detachDrawerButton(v, clearEffect = current.isCategoryTab)
            }
        }
        state.layoutListener = listener
        view.addOnLayoutChangeListener(listener)
    }

    private fun detachDrawerButton(view: View, clearEffect: Boolean) {
        val state = drawerButtonStates.remove(view) ?: return
        state.layoutListener?.let(view::removeOnLayoutChangeListener)
        state.savedOutlineProvider?.let { view.outlineProvider = it }
        state.savedClipToOutline?.let { view.clipToOutline = it }
        if (clearEffect) {
            applyBackdropRenderEffect(view, null)
        }
    }

    private fun applyDrawerButtonEffect(
        view: View,
        state: DrawerButtonState,
        settings: PanelSettings,
        force: Boolean = false,
    ) {
        if (view.width <= 1 || view.height <= 1) return
        val pillRect = Rect()
        val radius = resolveDrawerPillRectAndRadius(view, pillRect)
        if (pillRect.width() <= 1 || pillRect.height() <= 1) return
        val night = settings.isNight(view.context)
        if (state.lastSettings == settings &&
            state.lastRect == pillRect &&
            abs(state.lastRadius - radius) <= 0.5f &&
            abs(state.lastProgress - state.progress) <= 0.01f &&
            state.lastNight == night
        ) {
            if (force) {
                state.appliedEffect?.let { applyBackdropRenderEffect(view, it) }
            }
            return
        }
        val density = view.resources.displayMetrics.density.coerceAtLeast(1f)
        val eff = settings.forFeature(LiquidGlassFeature.LAUNCHER)
        val effect = NativeLiquidGlass.createBackdropGlassEffect(
            host = view,
            width = pillRect.width().toFloat(),
            height = pillRect.height().toFloat(),
            radius = radius,
            density = density,
            night = night,
            settings = eff,
            progress = state.progress,
            offsetX = pillRect.left.toFloat(),
            offsetY = pillRect.top.toFloat(),
            role = LiquidGlassSurfaceRole.BUTTON,
            scope = LiquidGlassScope.LAUNCHER,
        )
        applyBackdropRenderEffect(view, effect)
        state.appliedEffect = effect
        state.lastSettings = settings
        state.lastRect.set(pillRect)
        state.lastRadius = radius
        state.lastProgress = state.progress
        state.lastNight = night
    }

    private fun resolveDrawerPillRectAndRadius(view: View, outRect: Rect): Float {
        val outline = Outline()
        val hasOutlineRect = runCatching {
            val provider = view.outlineProvider ?: return@runCatching false
            provider.getOutline(view, outline)
            outline.getRect(outRect)
        }.getOrDefault(false)
        if (hasOutlineRect && !outRect.isEmpty) {
            val r = outline.radius
            return if (r > 0f) r else min(outRect.width(), outRect.height()) * 0.5f
        }
        if (view is ViewGroup && view.javaClass.simpleName == "HighlightStrokeSearchBgView") {
            val searchBg = findDescendantBySimpleName(view, "SearchBarBackgroundView")
            if (searchBg != null && searchBg.width > 1 && searchBg.height > 1) {
                var left = 0
                var top = 0
                var cur: View? = searchBg
                while (cur != null && cur !== view) {
                    left += cur.left
                    top += cur.top
                    cur = cur.parent as? View
                }
                outRect.set(left, top, left + searchBg.width, top + searchBg.height)
                return min(outRect.width(), outRect.height()) * 0.5f
            }
        }
        outRect.set(0, 0, view.width, view.height)
        return min(view.width, view.height) * 0.5f
    }

    private fun findDescendantBySimpleName(group: ViewGroup, simpleName: String, depth: Int = 0): View? {
        if (depth > 4) return null
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child.javaClass.simpleName == simpleName) return child
            if (child is ViewGroup) {
                findDescendantBySimpleName(child, simpleName, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun applyBackdropRenderEffect(view: View, effect: RenderEffect?) {
        val method = resolveBackdropRenderEffectMethod(view.javaClass.classLoader) ?: return
        runCatching { method.invoke(null, effect, view) }
            .onFailure { ModuleDebugLog.w("GlassSoundbar", "setBackgroundRenderEffect failed on ${view.javaClass.simpleName}", it) }
    }

    private fun resolveBackdropRenderEffectMethod(loader: ClassLoader?): Method? {
        if (setBackgroundRenderEffectResolved) return setBackgroundRenderEffectMethod
        setBackgroundRenderEffectResolved = true
        setBackgroundRenderEffectMethod = runCatching {
            val cls = Class.forName("com.oplus.view.OplusViewBackgroundRenderEffect", false, loader)
            cls.getDeclaredMethod("setBackgroundRenderEffect", RenderEffect::class.java, View::class.java)
                .apply { isAccessible = true }
        }.onFailure { ModuleDebugLog.w("GlassSoundbar", "OplusViewBackgroundRenderEffect unavailable", it) }.getOrNull()
        return setBackgroundRenderEffectMethod
    }

    @Suppress("UNCHECKED_CAST")
    private fun resolveWeakContext(drawable: Drawable): Context? =
        runCatching { (Reflect.field(drawable, "mWeakLauncher") as? WeakReference<Context>)?.get() }.getOrNull()
}
