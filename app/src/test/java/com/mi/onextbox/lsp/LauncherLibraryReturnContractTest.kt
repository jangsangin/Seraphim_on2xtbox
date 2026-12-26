package com.mi.onextbox.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** App return and folder close in the library: the parts that are easy to undo by accident. */
class LauncherLibraryReturnContractTest {
    private fun source(name: String): String = sequenceOf("app/src/main/java", "src/main/java")
        .map { File(it, "com/mi/onextbox/lsp/$name") }.first(File::isFile).readText()

    @Test
    fun homeStaysHiddenWithoutTouchingNativeAlpha() {
        val hook = source("LauncherCategoryPageHooker.kt")
        val show = hook.substringAfter("private fun showDesktop(").substringBefore("fun animateFolder(")
        assertTrue(show.contains("transitionAlpha"))
        assertFalse(show.contains("view.alpha"))
        assertTrue(hook.substringAfter("fun dispose(").substringBefore("fun abort(").contains("showDesktop(true)"))
    }

    @Test
    fun returnKeepsTheLibraryAsContent() {
        val hook = source("LauncherCategoryPageHooker.kt")
        assertTrue(hook.contains("isAllAppState=true"))
        assertTrue(hook.split("session.keepReturnState()").size - 1 >= 3)
    }

    @Test
    fun onlyLandscapeStartsSkipTheRotationWait() {
        val wait = source("LauncherCategoryPageHooker.kt").substringAfter("part(\"launch after landscape return\")")
            .substringBefore("part(\"folder fade\")")
        assertTrue(wait.contains("LauncherLandscapeLayout.landscape(activity)"))
    }

    @Test
    fun returnGestureIsNotASwipeOutOfTheLibrary() {
        val down = source("LauncherCategoryPageHooker.kt").substringAfter("MotionEvent.ACTION_DOWN -> {")
            .substringBefore("MotionEvent.ACTION_POINTER_DOWN")
        val ignored = down.indexOf("if (launchedFromPanel && hasActivePanel) {")
        assertTrue(ignored >= 0 && ignored < down.indexOf("candidateAt(event)"))
    }

    @Test
    fun layoutIgnoresAnimationScale() {
        val top = source("LauncherCategoryPanel.kt").substringAfter("private fun windowTop(").substringBefore("private fun layoutTop(")
        assertFalse(top.contains("getLocationInWindow"))
    }

    /** 리노's video of 12-26: the icon landed 9 px left of its place and 4 % too big, then jumped. */
    @Test
    fun closingAppLandsOnTheIconAsItIsDrawn() {
        val scale = 0.964f
        val left = LauncherCategoryPageRules.scaledEdge(45f, 290f, scale)
        val right = LauncherCategoryPageRules.scaledEdge(241f, 290f, scale)
        assertEquals(8.8f, left - 45f, 0.1f)
        assertEquals(196f * scale, right - left, 0.01f)
        val hook = source("LauncherCategoryPageHooker.kt").substringAfter("part(\"icon landing\")").substringBefore("part(\"launch after")
        assertTrue(hook.contains("chain.getArg(2) == false"))
    }
}
