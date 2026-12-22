package com.mi.onextbox.diagnostics

import android.app.ApplicationExitInfo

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
     *
     * [requestedExits] returns how many exits between two starts were asked for (force-stop, scope restart). Those
     * starts are not a loop: on 12-22 restarting the launcher four times to apply settings turned every launcher
     * feature off until reboot. It is only consulted when protection would latch or is already latched by starts.
     */
    fun start(state: State, now: Long, requestedExits: (from: Long, to: Long) -> Int = { _, _ -> 0 }): State {
        fun loops(starts: List<Long>) = starts.size >= START_LIMIT &&
            starts.size - requestedExits(starts.first(), starts.last()) >= START_LIMIT
        if (state.blocked && (state.crashes.size >= LIMIT || state.starts.size < START_LIMIT || loops(state.starts))) {
            return state
        }
        val recent = (state.starts.filter { it <= now && now - it <= WINDOW_MS } + now).takeLast(START_LIMIT)
        return state.copy(starts = recent, blocked = loops(recent))
    }

    /** ApplicationExitInfo reasons that mean somebody asked for the exit; crashes, ANRs and system kills do not. */
    fun isRequestedExit(reason: Int, status: Int): Boolean = when (reason) {
        ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED,
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> true
        // The app restarts SystemUI with pkill and the phone process with kill -9.
        ApplicationExitInfo.REASON_SIGNALED -> status == SIGTERM || status == SIGKILL
        else -> false
    }

    private const val SIGKILL = 9
    private const val SIGTERM = 15

    fun scope(process: String, system: Boolean): String? = when {
        system -> "system"
        process == "com.android.phone" -> process
        process == "com.android.systemui" -> process
        process in setOf("com.android.launcher", "com.android.launcher3", "com.oplus.launcher", "com.oneplus.launcher") -> process
        else -> null
    }
}
