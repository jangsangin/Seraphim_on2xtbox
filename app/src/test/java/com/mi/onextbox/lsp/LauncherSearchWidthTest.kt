package com.mi.onextbox.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LauncherSearchWidthTest {
    @Test fun widthScalesFromTheLauncherBaselineAndStaysOnScreen() {
        assertEquals(600, LauncherSearchWidth.scaledWidth(1000, 60, 1200))
        assertEquals(1100, LauncherSearchWidth.scaledWidth(1000, 110, 1200))
        assertEquals(1080, LauncherSearchWidth.scaledWidth(1000, 120, 1080))
        assertEquals(600, LauncherSearchWidth.scaledWidth(1000, 10, 1200))
        assertNull(LauncherSearchWidth.scaledWidth(-1, 80, 1200))
        assertNull(LauncherSearchWidth.scaledWidth(1000, 80, 0))
    }

    @Test fun widthIsAppliedAfterTheHotseatResetIt() {
        val source = source("LauncherSearchWidth")
        assertTrue(source.indexOf("chain.proceed()") < source.indexOf("bar.measure("))
        assertTrue("params.width =" !in source)
    }

    @Test fun childScaleFieldsAreReadWithoutAssumingPrimitives() {
        // 17.6.3 declares mChildScaleX/Y as java.lang.Float; getFloat/setFloat throw on it.
        val source = source("LauncherSearchBar")
        assertTrue("getFloat(" !in source && "setFloat(" !in source)
    }

    private fun source(name: String): String = listOf("app/src", "src").map {
        File(it, "main/java/com/mi/onextbox/lsp/$name.kt")
    }.first(File::isFile).readText()
}
