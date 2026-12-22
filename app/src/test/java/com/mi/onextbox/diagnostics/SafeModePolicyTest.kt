package com.mi.onextbox.diagnostics

import android.app.ApplicationExitInfo
import org.junit.Assert.*
import org.junit.Test

class SafeModePolicyTest {
    @Test fun threeCrashesWithinWindowLatchUntilReboot() {
        var state = SafeModePolicy.State("boot-a")
        state = SafeModePolicy.crash(state, 1000)
        state = SafeModePolicy.crash(state, 2000)
        assertFalse(state.blocked)
        state = SafeModePolicy.crash(state, 3000)
        assertTrue(state.blocked)
        assertTrue(SafeModePolicy.crash(state, 900000).blocked)
        assertTrue(SafeModePolicy.forBoot(state, "boot-a").blocked)
        assertFalse(SafeModePolicy.forBoot(state, "boot-b").blocked)
    }

    @Test fun isolatedCrashesDoNotAccumulateForever() {
        var state = SafeModePolicy.State("boot")
        listOf(1L, 130000L, 260000L).forEach { state = SafeModePolicy.crash(state, it) }
        assertFalse(state.blocked)
        assertEquals(listOf(260000L), state.crashes)
    }

    @Test fun onlyMainHighRiskProcessesAreProtected() {
        assertEquals("system", SafeModePolicy.scope("system_server", true))
        assertEquals("com.android.systemui", SafeModePolicy.scope("com.android.systemui", false))
        assertEquals("com.android.launcher", SafeModePolicy.scope("com.android.launcher", false))
        assertEquals("com.android.phone", SafeModePolicy.scope("com.android.phone", false))
        assertNull(SafeModePolicy.scope("com.android.phone:remote", false))
        assertNull(SafeModePolicy.scope("com.android.settings", false))
        assertNull(SafeModePolicy.scope("com.android.systemui:screenshot", false))
    }

    @Test fun scopeIsolation() {
        val original = SafeModePolicy.State("boot")
        var system = original
        repeat(3) { system = SafeModePolicy.crash(system, it.toLong()) }
        assertTrue(system.blocked)
        assertFalse(original.blocked)
        assertTrue(original.crashes.isEmpty())
    }

    @Test fun phoneCrashProtectionIsIsolatedAndClearedByANewBoot() {
        var phone = SafeModePolicy.forBoot(null, "boot-a")
        val ui = SafeModePolicy.forBoot(null, "boot-a")
        repeat(3) { phone = SafeModePolicy.crash(phone, it * 1000L) }
        assertTrue(phone.blocked)
        assertFalse(ui.blocked)
        assertTrue(SafeModePolicy.forBoot(phone, "boot-a").blocked)
        assertFalse(SafeModePolicy.forBoot(phone, "boot-b").blocked)
    }

    @Test fun restartLoopLatchesWithoutJavaCrashes() {
        // A native crash never reaches the Java handler; four starts in the window (three restarts) latch.
        var state = SafeModePolicy.forBoot(null, "boot-a")
        listOf(1000L, 6000L, 11000L).forEach { state = SafeModePolicy.start(state, it) }
        assertFalse(state.blocked)
        state = SafeModePolicy.start(state, 16000L)
        assertTrue(state.blocked)
        assertTrue(state.crashes.isEmpty())
        assertTrue(SafeModePolicy.forBoot(state, "boot-a").blocked)
        assertFalse(SafeModePolicy.forBoot(state, "boot-b").blocked)
    }

    @Test fun occasionalRestartsDoNotLatch() {
        // Boot start, then a restart after a module update and one more much later.
        var state = SafeModePolicy.forBoot(null, "boot")
        listOf(5000L, 60000L, 200000L, 300000L).forEach { state = SafeModePolicy.start(state, it) }
        assertFalse(state.blocked)
        assertEquals(listOf(200000L, 300000L), state.starts)
    }

    @Test fun restartsAskedForByThePersonDoNotLatch() {
        // 12-22 launcher log: four force-stops in two minutes while trying settings.
        val starts = listOf(5000L, 23000L, 56000L, 110000L, 143000L)
        val exits = listOf(22900L, 55900L, 109900L, 142900L)
        var state = SafeModePolicy.forBoot(null, "boot")
        starts.forEach { state = SafeModePolicy.start(state, it) { from, to -> exits.count { exit -> exit in from..to } } }
        assertFalse(state.blocked)
        // A real loop that follows still latches once its own starts fill the window.
        listOf(150000L, 155000L, 160000L, 165000L).forEach {
            state = SafeModePolicy.start(state, it) { from, to -> exits.count { exit -> exit in from..to } }
        }
        assertTrue(state.blocked)
    }

    @Test fun protectionLatchedByRequestedRestartsIsReleasedButCrashesStayLatched() {
        val latched = SafeModePolicy.State("boot", blocked = true, starts = listOf(1L, 2L, 3L, 4L))
        assertFalse(SafeModePolicy.start(latched, 500000L) { _, _ -> 3 }.blocked)
        assertTrue(SafeModePolicy.start(latched, 500000L) { _, _ -> 0 }.blocked)
        val crashed = latched.copy(crashes = listOf(1L, 2L, 3L))
        assertTrue(SafeModePolicy.start(crashed, 500000L) { _, _ -> 3 }.blocked)
    }

    @Test fun onlyRequestedExitReasonsAreExcused() {
        assertTrue(SafeModePolicy.isRequestedExit(ApplicationExitInfo.REASON_USER_REQUESTED, 0))
        assertTrue(SafeModePolicy.isRequestedExit(ApplicationExitInfo.REASON_SIGNALED, 15))
        assertTrue(SafeModePolicy.isRequestedExit(ApplicationExitInfo.REASON_SIGNALED, 9))
        assertFalse(SafeModePolicy.isRequestedExit(ApplicationExitInfo.REASON_SIGNALED, 6))
        listOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE, ApplicationExitInfo.REASON_LOW_MEMORY)
            .forEach { assertFalse(SafeModePolicy.isRequestedExit(it, 0)) }
    }
}
