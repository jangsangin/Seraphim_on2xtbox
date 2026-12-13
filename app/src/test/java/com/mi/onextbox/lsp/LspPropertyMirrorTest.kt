package com.mi.onextbox.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LspPropertyMirrorTest {
    private val keys = listOf("persist.sys.oost.launcher_dock", "oost.launcher_dock")

    @Test
    fun offValueDeletesInsteadOfWriting() {
        val commands = LspPropertyMirror.commands(keys, "0")
        assertEquals(2, commands.size)
        commands.forEach { command ->
            assertFalse(command, command.startsWith("setprop"))
            assertTrue(command, command.startsWith("if [ -n \"$(getprop "))
            assertTrue(command, command.contains("resetprop -p -d "))
        }
    }

    @Test
    fun enabledValueWritesOnlyThePersistMirror() {
        val commands = LspPropertyMirror.commands(keys, "1")
        assertEquals("setprop persist.sys.oost.launcher_dock '1'", commands[0])
        assertFalse(commands[1].startsWith("setprop oost."))
        assertTrue(commands[1].contains("getprop oost.launcher_dock"))
    }

    @Test
    fun emptyValueIsTreatedAsCleared() {
        assertTrue(LspPropertyMirror.isClearedValue(""))
        assertTrue(LspPropertyMirror.isClearedValue("0"))
        assertFalse(LspPropertyMirror.isClearedValue("12"))
    }

    @Test
    fun sweepOnlyTouchesOostMirrors() {
        val sweep = LspPropertyMirror.sweepCommand()
        assertTrue(sweep.contains("(persist\\.sys\\.)?oost\\."))
        assertTrue(sweep.contains("persist.sys.oost.*)"))
    }

    @Test
    fun syncHelpersNoLongerWriteEveryMirrorDirectly() {
        val source = File("src/main/java/com/mi/onextbox/lsp/LspConfig.kt").readText()
        assertFalse(source.contains("propertyKeys.map { key -> \"setprop"))
        assertEquals(2, Regex("LspPropertyMirror\\.commands\\(propertyKeys, value\\)").findAll(source).count())
        assertTrue(source.contains("LspPropertyMirror.sweepCommand()"))
    }
}
