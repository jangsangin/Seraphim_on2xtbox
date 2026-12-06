package com.mi.onextbox.lsp

import android.graphics.drawable.Drawable
import android.os.Looper
import android.view.View
import android.widget.ImageView
import com.mi.onextbox.lsp.compat.HotReloadLifecycle
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Pure sizing rules for [DeviceSpaceIconSizeGuard], kept free of Android views for unit tests. */
internal object DeviceSpaceIconSizeRules {
    /** Stock device-space glyphs are 24dp; anything this large is a broken theme resource. */
    const val OVERSIZED_DP = 72
    /** Fallback box for wrap_content icons, matching the stock glyph size. */
    const val FALLBACK_DP = 24
    const val PACKAGE_PREFIX = "com.oplus.deviceplugin."

    fun isOversized(intrinsicWidth: Int, intrinsicHeight: Int, density: Float): Boolean {
        val limit = OVERSIZED_DP * density
        return intrinsicWidth > limit || intrinsicHeight > limit
    }

    /** A fixed layout size wins; wrap_content/match_parent fall back to the stock glyph size. */
    fun box(layoutSize: Int?, density: Float): Int =
        layoutSize?.takeIf { it > 0 } ?: Math.round(FALLBACK_DP * density)

    fun isDeviceSpaceClass(name: String): Boolean = name.startsWith(PACKAGE_PREFIX)
}

/**
 * Keeps icons in the control center "my devices" panel at their intended size even when a
 * theme overlay ships an oversized drawable (for example an 800dp `icon_separate_default_watch`).
 * It only acts on an ImageView inside the device plugin hierarchy whose drawable is oversized,
 * and only constrains how that view measures and scales; the drawable itself is left untouched.
 */
internal object DeviceSpaceIconSizeGuard {
    private const val KEY = "systemui:device-space-icon-size"
    private const val TAG = "ONextBox-DeviceIconSize"

    private data class Saved(val maxWidth: Int, val maxHeight: Int, val adjust: Boolean, val scale: ImageView.ScaleType)

    private val saved = WeakHashMap<ImageView, Saved>()
    private val pending = WeakHashMap<ImageView, View.OnAttachStateChangeListener>()
    private val active = AtomicBoolean(true)
    private val reported = AtomicBoolean()
    private val logged = AtomicBoolean()

    fun hook() {
        active.set(true)
        val setDrawable = ImageView::class.java.getDeclaredMethod("setImageDrawable", Drawable::class.java)
        val setResource = ImageView::class.java.getDeclaredMethod("setImageResource", Int::class.javaPrimitiveType)
        listOf(setDrawable, setResource).forEach { method ->
            ModernHookRegistry.installFast("$KEY:${method.name}", method) { chain ->
                val result = chain.proceed()
                (chain.thisObject as? ImageView)?.let(::check)
                result
            }
        }
        HotReloadLifecycle.register(KEY, detach = {
            active.set(false)
            synchronized(pending) { pending.toMap().also { pending.clear() } }
                .forEach { (view, listener) -> view.removeOnAttachStateChangeListener(listener) }
            synchronized(saved) { saved.keys.toList() }.forEach(::restore)
        }, resumeAfterRejection = { active.set(true) })
    }

    private fun check(view: ImageView) {
        if (!active.get() || HotReloadLifecycle.isRetiring || Looper.myLooper() !== Looper.getMainLooper()) return
        runCatching {
            val drawable = view.drawable
            val density = view.resources.displayMetrics.density
            val oversized = drawable != null &&
                DeviceSpaceIconSizeRules.isOversized(drawable.intrinsicWidth, drawable.intrinsicHeight, density)
            if (!oversized) {
                // A normal drawable replaced the broken one: give the view back its own sizing.
                if (synchronized(saved) { saved.containsKey(view) }) restore(view)
                return
            }
            when (inDeviceSpace(view)) {
                true -> constrain(view, density)
                null -> recheckOnAttach(view)
                false -> Unit
            }
        }.onFailure {
            if (reported.compareAndSet(false, true)) HookLog.w(TAG, "Device icon size guard unavailable", it)
        }
    }

    /** true/false once the view is attached; null while detached (e.g. during inflation or binding). */
    private fun inDeviceSpace(view: View): Boolean? {
        var current: Any? = view
        while (current is View) {
            if (DeviceSpaceIconSizeRules.isDeviceSpaceClass(current.javaClass.name)) return true
            current = current.parent
        }
        return if (view.isAttachedToWindow) false else null
    }

    private fun recheckOnAttach(view: ImageView) {
        synchronized(pending) {
            if (pending.containsKey(view)) return
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    synchronized(pending) { pending.remove(view) }
                    check(view)
                }
                override fun onViewDetachedFromWindow(v: View) = Unit
            }
            pending[view] = listener
            view.addOnAttachStateChangeListener(listener)
        }
    }

    private fun constrain(view: ImageView, density: Float) {
        synchronized(saved) {
            if (!saved.containsKey(view)) saved[view] = Saved(view.maxWidth, view.maxHeight, view.adjustViewBounds, view.scaleType)
        }
        val params = view.layoutParams
        val width = DeviceSpaceIconSizeRules.box(params?.width, density)
        val height = DeviceSpaceIconSizeRules.box(params?.height, density)
        if (view.maxWidth != width) view.maxWidth = width
        if (view.maxHeight != height) view.maxHeight = height
        if (!view.adjustViewBounds) view.adjustViewBounds = true
        if (view.scaleType != ImageView.ScaleType.FIT_CENTER) view.scaleType = ImageView.ScaleType.FIT_CENTER
        if (logged.compareAndSet(false, true)) HookLog.i(TAG,
            "Oversized device-space icon constrained to ${width}x${height}px in ${view.parent?.javaClass?.name}")
    }

    private fun restore(view: ImageView) {
        val state = synchronized(saved) { saved.remove(view) } ?: return
        runCatching {
            view.maxWidth = state.maxWidth
            view.maxHeight = state.maxHeight
            view.adjustViewBounds = state.adjust
            view.scaleType = state.scale
        }
    }
}
