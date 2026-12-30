package dev.glass.soundbar

import android.content.Context
import android.graphics.Canvas
import android.graphics.RenderNode
import android.view.View
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** Launcher owns its depth layer and overview scrim in a different process from SystemUI. */
internal object RecentsBackdrop {
    private val overlays = WeakHashMap<View, RenderNode>()
    private val depthScale = ThreadLocal<Float>()

    /** What the overview last drew over its wallpaper. Buttons there have to be covered in the same way. */
    var scrimArgb = 0
        private set

    fun scale(settings: PanelSettings, overview: Boolean): Float =
        if (overview && settings.enabled && settings.recentsLiquidGlass) {
            settings.recentsBackdropBlurScale.coerceIn(0f, 1f) / PanelSettings.DEFAULT_TINT_OPACITY
        } else 1f

    fun radius(stock: Int, factor: Float): Int =
        if (stock <= 0 || factor == 1f) stock else (stock * factor).roundToInt().coerceIn(0, 300)

    fun overlayColor(rgb: Int, alpha: Int, settings: PanelSettings): Int {
        val color = (rgb and 0xFFFFFF) or (alpha.coerceIn(0, 255) shl 24)
        return NativePanelTone.adjustColor(
            color, settings.recentsBackdropTone * 0.55f,
            settings.recentsBackdropOpacity / PanelSettings.DEFAULT_TINT_OPACITY,
        )
    }

    fun depthFactor(controller: Any): Float {
        val launcher = Reflect.fieldOrNull(controller, "mLauncher") as? Context ?: return 1f
        val manager = Reflect.call(launcher, "getStateManager") ?: return 1f
        val state = Reflect.call(manager, "getState") ?: return 1f
        if (Reflect.fieldOrNull(state, "overviewUi") != true) return 1f
        return scale(PanelSettings.read(launcher), true)
    }

    // Only affect transactions emitted inside the overview depth update. Keep the
    // launcher's animation progress and mirror parameters untouched.
    fun <T> withDepth(factor: Float, draw: () -> T): T {
        val previous = depthScale.get()
        depthScale.set(factor)
        return try {
            draw()
        } finally {
            if (previous == null) depthScale.remove() else depthScale.set(previous)
        }
    }

    fun transactionRadius(stock: Int): Int = radius(stock, depthScale.get() ?: 1f)

    fun drawScrim(scrim: Any, canvas: Canvas): Boolean {
        if (scrim.javaClass.simpleName != "OplusOverviewScrim") return false
        val root = Reflect.fieldOrNull(scrim, "mRoot") as? View ?: return false
        val settings = PanelSettings.read(root.context)
        val alpha = Reflect.fieldOrNull(scrim, "mScrimAlpha") as? Int ?: return false
        if (!settings.enabled || !settings.recentsLiquidGlass || alpha <= 0 ||
            !canvas.isHardwareAccelerated || root.width <= 0 || root.height <= 0
        ) {
            overlays.remove(root.rootView)?.discardDisplayList()
            return false
        }
        val rgb = Reflect.fieldOrNull(scrim, "mScrimColor") as? Int ?: return false
        val color = overlayColor(rgb, alpha, settings)
        // It fades in. A few steps are enough, and each one rebuilds the button's glass.
        val changed = kotlin.math.abs((color ushr 24) - (scrimArgb ushr 24)) >= 8 || color and 0xFFFFFF != scrimArgb and 0xFFFFFF
        if (changed || alpha == 255) {
            val before = scrimArgb
            scrimArgb = color
            if (before != color) root.post(NativeLauncherGlass::refreshRecents)
        }
        val node = overlays.getOrPut(root.rootView) { RenderNode("ColorGlassOverviewScrim") }
        node.setPosition(0, 0, root.width, root.height)
        val recording = node.beginRecording(root.width, root.height)
        try {
            recording.drawColor(color)
        } finally {
            node.endRecording()
        }
        canvas.drawRenderNode(node)
        return true
    }

    // LayerBlurDrawable supplies wallpaper pixels only. RenderEffectDrawable already
    // samples the composited backdrop and must not replay the tint a second time.
    fun drawLayerOverlay(host: View, canvas: Canvas) {
        val node = overlays[host.rootView] ?: return
        if (node.hasDisplayList()) canvas.drawRenderNode(node)
    }
}
