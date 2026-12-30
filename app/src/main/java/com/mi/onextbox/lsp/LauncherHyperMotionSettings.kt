package com.mi.onextbox.lsp

import android.content.Context
import com.mi.onextbox.lsp.compat.HookConfigSnapshot

/** HyperOS-style launcher motion: widget stack look, home depth and app window springs. */
internal object LauncherHyperMotionSettings {
    const val ENABLED = "launcher_hyper_motion"
    const val STACK = "launcher_hyper_motion_stack"
    const val STACK_BLUR = "launcher_hyper_motion_stack_blur"
    const val DEPTH = "launcher_hyper_motion_depth"
    const val WINDOW = "launcher_hyper_motion_window"

    val stackAmount = Number("launcher_hyper_stack_amount", 50, 200, 100)
    val depthScale = Number("launcher_hyper_depth_scale", 75, 100, 85)
    val speed = Number("launcher_hyper_speed", 50, 200, 100)

    val defaults = linkedMapOf(
        ENABLED to false,
        STACK to true,
        STACK_BLUR to true,
        DEPTH to true,
        WINDOW to true,
    )
    val numbers = listOf(stackAmount, depthScale, speed)

    data class Number(val key: String, val min: Int, val max: Int, val default: Int) {
        fun normalize(value: Int): Int = value.coerceIn(min, max)
    }

    data class State(val switches: Map<String, Boolean>, val values: Map<String, Int>) {
        fun enabled(key: String): Boolean = switches[key] ?: defaults.getValue(key)
        fun value(number: Number): Int = values[number.key] ?: number.default
    }

    fun state(context: Context): State {
        val prefs = LspPreferenceStore.prefs(context)
        return State(
            switches = defaults.mapValues { (key, default) -> prefs.getBoolean(key, default) },
            values = numbers.associate { it.key to it.normalize(prefs.getInt(it.key, it.default)) },
        )
    }

    fun enabled(context: Context): Boolean = LspPreferenceStore.prefs(context).getBoolean(ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) = set(context, ENABLED, enabled)

    /** Hook side. A feature runs only while the master switch is on too. */
    fun active(key: String = ENABLED): Boolean = read(ENABLED) && (key == ENABLED || read(key))

    fun value(number: Number): Int = number.normalize(HookConfigSnapshot.int(number.key, number.default) ?: number.default)

    fun set(context: Context, key: String, enabled: Boolean) =
        ModernXposedPreferenceSync.setBooleanAndSync(context, key, enabled)

    fun set(context: Context, number: Number, value: Int) =
        ModernXposedPreferenceSync.setIntAndSync(context, number.key, number.normalize(value))

    private fun read(key: String) = HookConfigSnapshot.boolean(key, defaults.getValue(key)) == true
}
