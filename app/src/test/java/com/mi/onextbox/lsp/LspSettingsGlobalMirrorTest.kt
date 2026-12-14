package com.mi.onextbox.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LspSettingsGlobalMirrorTest {
    private fun main(path: String) = File("src/main/java/com/mi/onextbox/$path").readText()

    @Test
    fun onlyKeysThatHooksReadAreStillCopied() {
        assertTrue(LspSettingsGlobalMirror.keeps(SettingsFixedRefreshRateRules.TOGGLE_KEY))
        assertTrue(LspSettingsGlobalMirror.keeps(LspConfig.SETTINGS_KEY_SETTINGS_FORCE_GLOBAL_EXTREME_REFRESH_RATE))
        assertFalse(LspSettingsGlobalMirror.keeps("oost_settings_force_google_entry"))
    }

    @Test
    fun sweepKeepsReadAndOwnedKeys() {
        val sweep = LspSettingsGlobalMirror.sweepCommand()
        assertTrue(sweep.startsWith("settings list global | sed -n "))
        for (key in listOf(
            SettingsFixedRefreshRateRules.TOGGLE_KEY,
            LspConfig.SETTINGS_KEY_SETTINGS_FORCE_GLOBAL_EXTREME_REFRESH_RATE,
            EsimDiagnosticsStore.SETTINGS_KEY_SNAPSHOT,
            PermissionStartAllowList.REQUEST_KEY,
            PermissionStartAllowList.RESULT_KEY,
        )) assertTrue(key, sweep.contains(key))
        assertTrue(sweep.contains("settings delete global \"\$key\""))
    }

    @Test
    fun configWritesSettingsGlobalOnlyThroughTheFilter() {
        val config = main("lsp/LspConfig.kt")
        assertEquals(1, Regex("settings put global").findAll(config).count())
        assertTrue(config.contains("if (LspSettingsGlobalMirror.keeps(settingsGlobalKey))"))
        assertEquals(1, Regex("LspSettingsGlobalMirror\\.sweepCommand\\(\\)").findAll(config).count())
    }
}
