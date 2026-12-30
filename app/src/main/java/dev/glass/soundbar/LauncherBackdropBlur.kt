package dev.glass.soundbar

import java.lang.reflect.Method

/**
 * ColorOS keeps one live, blurred picture of what lies behind the launcher, and every folder draws its part of
 * it. The launcher asks for a radius of 120, which leaves nothing to look through. This asks for less.
 */
internal object LauncherBackdropBlur {
    /** The same as the Control Center backdrop, so both kinds of glass look alike. */
    private const val CLEAR_RADIUS = 24f

    private var param: Any? = null
    private var stock = 0f
    private var wanted: Float? = null
    private var applied = 0f

    fun method(): Method = Class.forName("com.oplus.graphics.OplusGlobalEffect")
        .getMethod("setEffectParam", Class.forName("com.oplus.graphics.OplusGlobalEffectParam"))

    /** The launcher, or [sync], is about to hand over [value]. */
    @Synchronized
    fun onParam(value: Any) {
        val field = runCatching { value.javaClass.getField("blurRadius") }.getOrNull() ?: return
        if (value !== param) {
            param = value
            stock = field.getFloat(value)
        }
        applied = wanted?.coerceAtMost(stock) ?: stock
        field.setFloat(value, applied)
        ModuleDebugLog.i("GlassSoundbar", "Launcher backdrop blur: ${stock.toInt()} -> ${applied.toInt()}")
    }

    /** Follows the settings. Only does something when the radius has to change. */
    fun sync(settings: PanelSettings) {
        val radius = if (settings.enabled && settings.launcherLiquidGlass && settings.mochiGlassEngine) CLEAR_RADIUS else null
        val value = synchronized(this) {
            if (wanted == radius) return
            wanted = radius
            param
        }
        if (value == null) {
            ModuleDebugLog.i("GlassSoundbar", "Launcher backdrop blur: the launcher has not set it yet")
            return
        }
        runCatching { method().invoke(null, value) }
            .onFailure { ModuleDebugLog.w("GlassSoundbar", "Launcher backdrop blur could not be changed", it) }
    }
}
