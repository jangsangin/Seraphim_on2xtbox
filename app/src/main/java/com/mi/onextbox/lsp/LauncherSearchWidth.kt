package com.mi.onextbox.lsp

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.mi.onextbox.lsp.compat.HookConfigSnapshot
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import kotlin.math.roundToInt

internal object LauncherSearchWidth {
    const val CHINA = "launcher_dock_search_width_china"
    const val GOOGLE = "launcher_dock_search_width_google"
    const val DEFAULT = 100
    const val MIN = 60
    const val MAX = 120

    fun read(context: Context, key: String): Int =
        LspPreferenceStore.prefs(context).getInt(key, DEFAULT).coerceIn(MIN, MAX)

    fun save(context: Context, key: String, percent: Int) =
        ModernXposedPreferenceSync.setIntAndSync(context, key, percent.coerceIn(MIN, MAX))

    /** Null while the launcher has no usable width yet. */
    fun scaledWidth(original: Int, percent: Int, available: Int): Int? =
        if (original <= 0 || available <= 0) null
        else (original * (percent.coerceIn(MIN, MAX) / 100f)).roundToInt().coerceIn(1, available)

    fun install(loader: ClassLoader, mode: Int) {
        val key = if (mode == LspConfig.LAUNCHER_SEARCH_BAR_MODE_CHINA) CHINA else GOOGLE
        val container = loader.loadClass("com.android.launcher.bottomsearch.BottomSearchBoxContainerView")
        val layer = loader.loadClass("com.android.launcher3.OplusDragLayer")
        val measure = layer.getDeclaredMethod("onMeasure", Integer.TYPE, Integer.TYPE)
        val launcher = loader.loadClass("com.android.launcher.Launcher")
        val dragLayer = launcher.getMethod("getDragLayer")

        fun dock(parent: ViewGroup): View? {
            for (index in 0 until parent.childCount) {
                val child = parent.getChildAt(index)
                if (container.isInstance(child)) return child
            }
            return null
        }

        // The hotseat resets the bar's LayoutParams.width while the drag layer measures its children
        // (17.6.3), so a width set before that pass is lost. Measure the bar again afterwards; the
        // params keep the launcher's own width as the baseline and FrameLayout lays out the measured size.
        ModernHookRegistry.installFast("dockSearch:measureWidth", measure) { chain ->
            val result = chain.proceed()
            val percent = HookConfigSnapshot.int(key, DEFAULT) ?: DEFAULT
            if (percent == DEFAULT) return@installFast result
            val parent = chain.thisObject as ViewGroup
            val bar = dock(parent)?.takeIf { it.visibility != View.GONE } ?: return@installFast result
            val params = bar.layoutParams as? FrameLayout.LayoutParams ?: return@installFast result
            val available = parent.measuredWidth - parent.paddingLeft - parent.paddingRight -
                params.leftMargin - params.rightMargin
            val width = scaledWidth(params.width, percent, available) ?: return@installFast result
            if (width != bar.measuredWidth) {
                bar.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(bar.measuredHeight, View.MeasureSpec.EXACTLY),
                )
                HookLog.i("ONextBox-Launcher", "Dock search width $percent%: ${params.width} -> $width px")
            }
            result
        }
        ModernHookRegistry.installFast("dockSearch:refreshWidth", launcher.getDeclaredMethod("onResume")) { chain ->
            val result = chain.proceed()
            (dragLayer.invoke(chain.thisObject) as? ViewGroup)?.let { dock(it)?.requestLayout() }
            result
        }
    }
}
