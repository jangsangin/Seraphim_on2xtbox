package com.mi.onextbox.diagnostics

internal object SafeModePolicy {
    const val MANUAL = "developer_safe_mode"
    const val AUTOMATIC = "developer_auto_safe_mode"
    const val WINDOW_MS = 120_000L
    const val LIMIT = 3
    /** Process starts within [WINDOW_MS] that latch protection: the first start plus [LIMIT] restarts. */
    const val START_LIMIT = LIMIT + 1

    data class State(
        val boot: String,
        val crashes: List<Long> = emptyList(),
        val blocked: Boolean = false,
        val starts: List<Long> = emptyList(),
    )

    fun forBoot(state: State?, boot: String): State =
        state?.takeIf { it.boot == boot } ?: State(boot)

    fun crash(state: State, now: Long): State {
        if (state.blocked) return state
        val recent = (state.crashes.filter { it <= now && now - it <= WINDOW_MS } + now).takeLast(LIMIT)
        return state.copy(crashes = recent, blocked = recent.size >= LIMIT)
    }

    /**
     * Counts process starts in this boot. A native crash, a RenderThread abort or a kill by the system never reaches
     * the Java uncaught-exception handler, so [crash] missed them: on 12-14 a SystemUI build crash-looped (only the
     * wallpaper blinked) and protection never latched. A start-up loop latches the same way.
     */
    fun start(state: State, now: Long): State {
        if (state.blocked) return state
        val recent = (state.starts.filter { it <= now && now - it <= WINDOW_MS } + now).takeLast(START_LIMIT)
        return state.copy(starts = recent, blocked = recent.size >= START_LIMIT)
    }

    fun scope(process: String, system: Boolean): String? = when {
        system -> "system"
        process == "com.android.phone" -> process
        process == "com.android.systemui" -> process
        process in setOf("com.android.launcher", "com.android.launcher3", "com.oplus.launcher", "com.oneplus.launcher") -> process
        else -> null
    }
}
