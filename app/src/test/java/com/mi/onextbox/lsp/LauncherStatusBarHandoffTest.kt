package com.mi.onextbox.lsp

import org.junit.Assert.*
import org.junit.Test

class LauncherStatusBarHandoffTest {
    private val status = 1
    private val visible = 0b111
    private val hidden = 0b110

    @Test fun staysHiddenWhileTheControlCentreIsOnTop() {
        var state = LauncherStatusBarHandoffHooker.next(false, "com.android.launcher", hidden, status)
        assertTrue(state)
        state = LauncherStatusBarHandoffHooker.next(state, "com.android.systemui", visible, status)
        assertTrue(state)
        assertTrue(LauncherStatusBarHandoffHooker.next(state, "com.android.launcher", hidden, status))
    }

    @Test fun otherAppsAndThePortraitHomeScreenGetTheStockStatusBar() {
        assertFalse(LauncherStatusBarHandoffHooker.next(true, "com.android.launcher", visible, status))
        assertFalse(LauncherStatusBarHandoffHooker.next(true, "com.example.app", hidden, status))
        assertFalse(LauncherStatusBarHandoffHooker.next(false, "com.android.systemui", visible, status))
    }
}
