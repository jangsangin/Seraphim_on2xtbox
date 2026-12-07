package com.mi.onextbox.lsp

import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.util.TypedValue
import com.mi.onextbox.lsp.compat.HotReloadLifecycle
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Pure sizing rules for [DeviceSpaceIconSizeGuard], kept free of Android views for unit tests. */
internal object DeviceSpaceIconSizeRules {
    /** Stock device-space glyphs are 24dp; anything past this is a broken theme resource. */
    const val OVERSIZED_DP = 72
    /** Size the stock "my devices" glyphs ship with. */
    const val STOCK_DP = 24
    const val PACKAGE = "com.android.systemui"

    /** SystemUI drawables used by the device plugin ("my devices") panel and its device rows. */
    private val deviceIcon = Regex(
        "^(icon_separate_.*|icon_headset_.*|ear_.*|icon_cross_device_.*|" +
            "icon_(pad|phone|pc|lamp|pencil|watch|band|tv|car|glasses|speaker|keyboard|mouse|tablet)_.*)$"
    )

    fun isOversized(intrinsicWidth: Int, intrinsicHeight: Int, density: Float): Boolean {
        val limit = OVERSIZED_DP * density
        return intrinsicWidth > limit || intrinsicHeight > limit
    }

    fun isDeviceIcon(packageName: String?, entryName: String?): Boolean =
        packageName == PACKAGE && entryName != null && deviceIcon.matches(entryName)

    /** Fits [width]x[height] into the stock square box, keeping the aspect ratio. */
    fun clamp(width: Int, height: Int, density: Float): Pair<Int, Int> {
        val box = Math.round(STOCK_DP * density).coerceAtLeast(1)
        if (width <= 0 || height <= 0) return box to box
        val scale = minOf(box.toFloat() / width, box.toFloat() / height)
        return Math.round(width * scale).coerceAtLeast(1) to Math.round(height * scale).coerceAtLeast(1)
    }
}

/**
 * Keeps icons in the control center "my devices" panel at their intended size even when a
 * theme overlay ships an oversized drawable (for example an 800dp `icon_separate_default_watch`).
 *
 * The device plugin does not only show these glyphs through a measured ImageView (a stretched
 * background or its own drawing code also take the intrinsic size), so the guard sits where
 * every path loads them: SystemUI's resource loader. Only an oversized drawable whose entry
 * name belongs to the device panel is wrapped, and the wrapper only reports a 24dp intrinsic
 * size; bounds, state, level and drawing still go to the theme's own artwork.
 */
internal object DeviceSpaceIconSizeGuard {
    private const val KEY = "systemui:device-space-icon-size"
    private const val TAG = "ONextBox-DeviceIconSize"

    private val active = AtomicBoolean(true)
    private val failed = AtomicBoolean()
    private val reported = ConcurrentHashMap.newKeySet<String>()

    private class ClampedIcon(drawable: Drawable, private val width: Int, private val height: Int) : DrawableWrapper(drawable) {
        override fun getIntrinsicWidth() = width
        override fun getIntrinsicHeight() = height
    }

    fun hook() {
        active.set(true)
        val load = HostClassLookup.load("android.content.res.ResourcesImpl").declaredMethods.single {
            it.name == "loadDrawable" && it.parameterTypes.contentEquals(arrayOf(
                Resources::class.java, TypedValue::class.java, Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Resources.Theme::class.java))
        }
        ModernHookRegistry.installFast("$KEY:load", load) { chain ->
            val result = chain.proceed()
            val drawable = result as? Drawable
            if (drawable == null || drawable is ClampedIcon || !active.get() || HotReloadLifecycle.isRetiring) result
            else guard(chain.getArg(0) as? Resources, chain.getArg(2) as? Int, drawable) ?: result
        }
        HotReloadLifecycle.register(KEY, detach = { active.set(false) }, resumeAfterRejection = { active.set(true) })
    }

    private fun guard(resources: Resources?, id: Int?, drawable: Drawable): Drawable? = runCatching {
        if (resources == null || id == null || id == 0) return null
        val density = resources.displayMetrics.density
        val width = drawable.intrinsicWidth
        val height = drawable.intrinsicHeight
        if (!DeviceSpaceIconSizeRules.isOversized(width, height, density)) return null
        val name = resources.getResourceEntryName(id)
        if (!DeviceSpaceIconSizeRules.isDeviceIcon(resources.getResourcePackageName(id), name)) return null
        val (clampedWidth, clampedHeight) = DeviceSpaceIconSizeRules.clamp(width, height, density)
        if (reported.add(name)) HookLog.i(TAG,
            "Oversized device icon $name ${width}x${height}px clamped to ${clampedWidth}x${clampedHeight}px")
        ClampedIcon(drawable, clampedWidth, clampedHeight)
    }.onFailure {
        if (failed.compareAndSet(false, true)) HookLog.w(TAG, "Device icon size guard unavailable", it)
    }.getOrNull()
}
