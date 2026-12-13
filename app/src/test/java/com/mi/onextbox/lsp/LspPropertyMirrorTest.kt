package com.mi.onextbox.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LspPropertyMirrorTest {
    private val keys = listOf("persist.sys.oost.launcher_dock", "oost.launcher_dock")

    @Test
    fun syncOnlyRemovesMirrorsThatHoldAValue() {
        val commands = LspPropertyMirror.commands(keys)
        assertEquals(2, commands.size)
        keys.zip(commands).forEach { (key, command) ->
            assertTrue(command, command.startsWith("if [ -n \"$(getprop $key)\" ]; then "))
            assertTrue(command, command.contains("resetprop -p -d $key "))
            assertTrue(command, command.endsWith("setprop $key ''; fi"))
        }
    }

    @Test
    fun sweepCoversPersistAndPlainMirrorsOnly() {
        val sweep = LspPropertyMirror.sweepCommand()
        assertTrue(sweep.startsWith("getprop | sed -nE "))
        assertTrue(sweep.contains("((persist\\.sys\\.)?oost\\.[^]]+)"))
        assertTrue(sweep.contains("resetprop -p -d \"\$key\""))
    }

    @Test
    fun configSyncNeverWritesAPropertyValue() {
        val mirror = File("src/main/java/com/mi/onextbox/lsp/LspPropertyMirror.kt").readText()
        assertFalse(Regex("setprop \\$[a-zA-Z]+ [^']").containsMatchIn(mirror))
        val config = File("src/main/java/com/mi/onextbox/lsp/LspConfig.kt").readText()
        assertFalse(config.contains("setprop "))
        assertEquals(2, Regex("LspPropertyMirror\\.commands\\(propertyKeys\\)").findAll(config).count())
        assertTrue(config.contains("LspPropertyMirror.sweepCommand()"))
    }

    @Test
    fun hooksDispatchOnlyAfterTheRemoteSnapshotIsReady() {
        // The mirrors can go only while every Hook read is answered by HookConfigSnapshot first.
        val entry = File("src/main/java/com/mi/onextbox/lsp/OosLspModuleEntry.kt").readText()
        val dispatch = entry.substringAfter("private fun dispatchLifecycle(").substringBefore("ModernHookRuntime.attach(this)")
        assertTrue(dispatch.contains("if (!HookConfigSnapshot.isAvailable) {"))
        assertTrue(dispatch.contains("deferLifecycle(target.export())"))
    }
}
