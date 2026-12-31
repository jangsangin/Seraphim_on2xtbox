package com.mi.onextbox.lsp

import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.SweepGradient
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import com.mi.onextbox.lsp.compat.ModernHookRegistry
import com.mi.onextbox.lsp.compat.ModernHookRuntime
import com.mi.onextbox.lsp.compat.ModernReflect
import io.github.libxposed.api.XposedInterface
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Port of jangsangin/oledblack MainHook. Checks the colour as a solid shape is drawn and draws it #000000 when it is
 * almost black. Only the on-screen canvas (BaseRecordingCanvas) is hooked, so icons drawn into bitmaps are left alone,
 * and text (drawText) and images (drawBitmap) are not hooked at all.
 */
internal object OledBlackHooker {
    private const val TAG = "ONextBox-OledBlack"
    private const val KEY = "oled-black"
    private val shapes = setOf(
        "drawRect", "drawRoundRect", "drawDoubleRoundRect", "drawPath", "drawPaint", "drawCircle", "drawOval", "drawArc",
    )

    /** The first package of a process owns it; later ones (WebView, plugins) share its canvas and its choice. */
    private val decided = AtomicBoolean()

    /** The app's own Paint is never changed: a copy with the new colour is passed on. */
    private val scratch = ThreadLocal.withInitial { Paint() }

    fun hook(packageName: String, processName: String, loader: ClassLoader) {
        if (!decided.compareAndSet(false, true)) return
        if (OledBlackRules.isExcluded(packageName) || OledBlackRules.isExcluded(processName)) return
        SystemUiHookActivation.installReversible(
            KEY, setOf(OledBlackSettings.ENABLED, OledBlackSettings.PACKAGES),
            enabled = { OledBlackSettings.selectedXposed(packageName) },
        ) { install(packageName, loader) }
    }

    private fun install(packageName: String, loader: ClassLoader) {
        val canvas = ModernReflect.findClass("android.graphics.BaseRecordingCanvas", loader)
        val methods = drawMethods(canvas)
        var count = 0
        fun add(target: Executable, hooker: XposedInterface.Hooker) {
            ModernHookRegistry.installFast("$KEY:${target.toGenericString()}", target, hooker)
            count++
        }
        methods.forEach { add(it, if (it.name == "drawColor") colorHook else paintHook) }
        listOf(LinearGradient::class.java, RadialGradient::class.java, SweepGradient::class.java)
            .flatMap { it.declaredConstructors.asList() }.forEach { add(it, gradientHook) }
        // Precompiled callers may have the draw calls inlined, which would bypass the hooks.
        listOf(ColorDrawable::class.java, GradientDrawable::class.java)
            .flatMap { type -> type.declaredMethods.filter { it.name == "draw" } }
            .forEach { runCatching { ModernHookRuntime.requireModule().deoptimize(it) } }
        HookLog.i(TAG, "$packageName 적용, 후킹 ${count}개")
    }

    private fun drawMethods(canvas: Class<*>): List<Method> {
        val names = shapes + "drawColor"
        val direct = canvas.declaredMethods.filter { it.name in names }
        if (direct.mapTo(mutableSetOf()) { it.name }.containsAll(names)) return direct
        return HiddenApiBypass.getDeclaredMethods(canvas).filterIsInstance<Method>().filter { it.name in names }
            .also { check(it.isNotEmpty()) { "Recording canvas draw methods unavailable" } }
    }

    private val paintHook = XposedInterface.Hooker { chain ->
        val black = runCatching { toBlack(chain.args.lastOrNull() as? Paint) }.getOrNull()
        if (black == null) chain.proceed() else {
            val args = chain.args.toTypedArray()
            args[args.size - 1] = black
            chain.proceed(args)
        }
    }

    private val colorHook = XposedInterface.Hooker { chain ->
        val args = chain.args
        val replacement: Any? = if (args.size > 1 && !isPlainMode(args[1])) null else when (val color = args.firstOrNull()) {
            is Int -> if (OledBlackRules.matches(color)) OledBlackRules.blacken(color) else null
            is Long -> runCatching { Color.toArgb(color) }.getOrNull()
                ?.takeIf(OledBlackRules::matches)?.let { Color.pack(OledBlackRules.blacken(it)) }
            else -> null
        }
        if (replacement == null) chain.proceed() else {
            val changed = args.toTypedArray()
            changed[0] = replacement
            chain.proceed(changed)
        }
    }

    /** Fades from the background colour to transparent must meet the now pure black background. */
    private val gradientHook = XposedInterface.Hooker { chain ->
        var changed: Array<Any?>? = null
        chain.args.forEachIndexed { index, arg ->
            val next: Any? = when (arg) {
                is Int -> if (OledBlackRules.matches(arg)) OledBlackRules.blacken(arg) else null
                is IntArray -> if (arg.none(OledBlackRules::matches)) null else IntArray(arg.size) {
                    if (OledBlackRules.matches(arg[it])) OledBlackRules.blacken(arg[it]) else arg[it]
                }
                else -> null
            }
            if (next != null) (changed ?: chain.args.toTypedArray().also { changed = it })[index] = next
        }
        changed?.let { chain.proceed(it) } ?: chain.proceed()
    }

    /** A black Paint when the drawn colour should change, else null. */
    private fun toBlack(paint: Paint?): Paint? {
        if (paint == null) return null
        val filter = paint.colorFilter
        val result = if (filter == null) {
            val color = paint.color
            if (!OledBlackRules.matches(color)) return null
            OledBlackRules.blacken(color)
        } else {
            // backgroundTint and the like: the visible colour is the filter's, not the Paint's.
            val tint = tintColor(filter)
            if (!OledBlackRules.matches(tint)) return null
            OledBlackRules.blackWithAlpha(tint ushr 24, paint.alpha)
        }
        // Image and gradient fills, and modes that mix with what is below, keep their own result.
        if (paint.shader != null || !isPlainMode(paint.blendMode)) return null
        return scratch.get()!!.apply {
            set(paint)
            colorFilter = null
            color = result
        }
    }

    /** Colour of a SRC_IN tint; 0 (transparent, never matched) for any other filter. */
    private fun tintColor(filter: ColorFilter): Int = when (filter) {
        is BlendModeColorFilter -> if (filter.mode == BlendMode.SRC_IN) filter.color else 0
        is PorterDuffColorFilter ->
            if (porterMode?.get(filter) == PorterDuff.Mode.SRC_IN) porterColor?.getInt(filter) ?: 0 else 0
        else -> 0
    }

    // Resolved once: a ROM without these private fields only skips such tints.
    private val porterMode by lazy { porterField("mMode") }
    private val porterColor by lazy { porterField("mColor") }
    private fun porterField(name: String): Field? = runCatching {
        PorterDuffColorFilter::class.java.getDeclaredField(name).apply { isAccessible = true }
    }.getOrNull()

    /** True when the painted colour itself ends up on screen. */
    private fun isPlainMode(mode: Any?): Boolean = when (mode) {
        null, PorterDuff.Mode.SRC_OVER, PorterDuff.Mode.SRC,
        BlendMode.SRC, BlendMode.SRC_OVER, BlendMode.SRC_ATOP, BlendMode.SRC_IN, BlendMode.SRC_OUT,
        BlendMode.DST_OVER, BlendMode.DST_ATOP -> true
        else -> false
    }
}
