package com.mi.onextbox.lsp

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class LauncherLandscapeHookContractTest {
    private fun source(name: String): String = listOf(File("src/main/java/com/mi/onextbox/lsp/$name.kt"),
        File("app/src/main/java/com/mi/onextbox/lsp/$name.kt")).first { it.isFile }.readText()

    /**
     * Hooks are installed before the launcher sets itself up. Reading a static field there initializes launcher
     * classes too early; on 12-23 LauncherState.TOGGLE_BAR crashed the launcher on every start.
     */
    @Test fun installingNeverInitializesLauncherClasses() {
        val installers = listOf(
            source("LauncherLandscapeLayout").substringAfter("fun install(loader").substringBefore("\n    }\n"),
            source("LauncherLandscapeFolders").substringAfter("fun install(loader").substringBefore("\n    }\n"),
            source("LauncherHomeRotation").substringAfter("fun install(loader").substringBefore("\n    }\n"),
        )
        for (text in installers) {
            assertTrue(text.contains("hook"))
            for (read in listOf(".get(null)", ".invoke(null", "getStatic", "callStatic", "Class.forName", "newInstance")) {
                assertFalse(read, text.contains(read))
            }
        }
        assertTrue(source("LauncherLandscapeLayout").contains("launcherLandscape() && call.argOrNull(0)?.let(::isEditState)"))
    }
}
