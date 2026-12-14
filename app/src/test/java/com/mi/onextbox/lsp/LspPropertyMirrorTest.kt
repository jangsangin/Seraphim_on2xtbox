package com.mi.onextbox.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LspPropertyMirrorTest {
    private fun main(path: String) = File("src/main/java/com/mi/onextbox/$path").readText()

    @Test
    fun sweepCoversPersistAndPlainMirrorsOnly() {
        val sweep = LspPropertyMirror.sweepCommand()
        assertTrue(sweep.startsWith("getprop | sed -nE "))
        assertTrue(sweep.contains("((persist\\.sys\\.)?oost\\.[^]]+)"))
        assertTrue(sweep.contains("resetprop -p -d \"\$key\""))
        assertTrue(sweep.endsWith("setprop \"\$key\" ''; done"))
    }

    @Test
    fun configNeitherWritesNorReadsPropertyMirrors() {
        val config = main("lsp/LspConfig.kt")
        assertFalse(config.contains("setprop "))
        assertFalse(config.contains("readSystemProperty"))
        assertFalse(config.contains("persist.sys."))
        assertFalse(config.contains("propertyKey"))
        assertFalse(main("lsp/LspXposedReads.kt").contains("readSystemProperty"))
        assertEquals(1, Regex("LspPropertyMirror\\.sweepCommand\\(\\)").findAll(config).count())
    }

    @Test
    fun hooksDispatchOnlyAfterTheRemoteSnapshotIsReady() {
        // The mirrors can go only while every Hook read is answered by HookConfigSnapshot first.
        val entry = main("lsp/OosLspModuleEntry.kt")
        val dispatch = entry.substringAfter("private fun dispatchLifecycle(").substringBefore("ModernHookRuntime.attach(this)")
        assertTrue(dispatch.contains("if (!HookConfigSnapshot.isAvailable) {"))
        assertTrue(dispatch.contains("deferLifecycle(target.export())"))
    }
}
