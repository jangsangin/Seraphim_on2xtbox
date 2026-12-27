package com.mi.onextbox.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherLandscapeAppMotionTest {
    /** Same shape as the launcher class: obfuscated names and no usable constructor from outside. */
    private class Settings(@JvmField var a: Boolean, @JvmField var b: Boolean, @JvmField var e: Boolean) {
        override fun toString() = "ContentAnimConfig(isAllAppState=$b, isPredictBack=$a, isFolderOpen=$e)"
    }

    @Test
    fun libraryFlagIsFoundOnTheRunningSettingsAndLeftAsItWas() {
        for (values in listOf(Triple(true, false, true), Triple(false, true, false))) {
            val settings = Settings(values.first, values.second, values.third)
            assertEquals("b", LauncherCategoryPageHooker.libraryContentFlag(settings).name)
            assertEquals(values, Triple(settings.a, settings.b, settings.e))
        }
    }

    @Test
    fun onlyRotationsCountAsTurned() {
        assertFalse(LauncherLandscapeAppMotion.turned(floatArrayOf(1f, 0f, 30f, 0f, 1f, 0f, 0f, 0f, 1f)))
        assertTrue(LauncherLandscapeAppMotion.turned(floatArrayOf(0f, 1f, 0f, -1f, 0f, 2772f, 0f, 0f, 1f)))
        assertTrue(LauncherLandscapeAppMotion.turned(floatArrayOf(0f, -1f, 1272f, 1f, 0f, 0f, 0f, 0f, 1f)))
    }

    /** The swipe is set up twice: first with a portrait home, then with the real one once the launcher is up. */
    @Test
    fun theRealHomeDecidesWhetherTheSwipeIsTurned() {
        assertTrue(LauncherLandscapeAppMotion.wideHome(1272, 2772, 1272))
        assertFalse(LauncherLandscapeAppMotion.wideHome(2772, 2772, 1272))
        assertFalse(LauncherLandscapeAppMotion.wideHome(2772, 1272, 2772))
        assertFalse(LauncherLandscapeAppMotion.wideHome(0, 2772, 1272))
    }

    /** 리노, 12-27: a portrait-only app closed oddly on the landscape home, its display is still in portrait. */
    @Test
    fun portraitAppsTurnFromTheLandscapeHomeToTheDisplay() {
        val screen = 1272 to 2772
        fun FloatArray.at(x: Float, y: Float) = this[0] * x + this[1] * y + this[2] to this[3] * x + this[4] * y + this[5]
        // Phone turned left: the top left of the home is the top right of the portrait display.
        val left = LauncherLandscapeAppMotion.turnToDisplay(0, 1, screen)!!
        assertEquals(1272f to 0f, left.at(0f, 0f))
        assertEquals(0f to 2772f, left.at(2772f, 1272f))
        // Phone turned right: it is the bottom left.
        val right = LauncherLandscapeAppMotion.turnToDisplay(0, 3, screen)!!
        assertEquals(0f to 2772f, right.at(0f, 0f))
        assertEquals(1272f to 0f, right.at(2772f, 1272f))
        assertTrue(LauncherLandscapeAppMotion.turned(left) && LauncherLandscapeAppMotion.turned(right))
        // The swipe may be told the rotation of the home; what the simulator applies then counts.
        assertEquals(0, LauncherLandscapeAppMotion.displayRotation(told = 1, applied = 3, home = 1))
        assertEquals(0, LauncherLandscapeAppMotion.displayRotation(told = 3, applied = 1, home = 3))
        assertEquals(0, LauncherLandscapeAppMotion.displayRotation(told = 0, applied = 0, home = 1))
        assertEquals(1, LauncherLandscapeAppMotion.displayRotation(told = 1, applied = 0, home = 1))
        // Apps that are in landscape themselves keep the path 리노 found natural.
        for (home in listOf(1, 3)) for (display in listOf(1, 3))
            assertNull(LauncherLandscapeAppMotion.turnToDisplay(display, home, screen))
        assertNull(LauncherLandscapeAppMotion.turnToDisplay(0, 1, 0 to 0))
    }

    /** Without a portrait profile the swipe of a portrait app fell back to the landscape one (log of 12-27 15:52). */
    @Test
    fun insetsKeepTheirPhysicalSideOnThePortraitDisplay() {
        // Phone turned left: the left of the home is the top of the phone (camera), its right the bottom.
        assertEquals(listOf(4, 1, 2, 3), LauncherLandscapeAppMotion.uprightInsets(1, 2, 3, 4, homeRotation = 1).toList())
        assertEquals(listOf(2, 3, 4, 1), LauncherLandscapeAppMotion.uprightInsets(1, 2, 3, 4, homeRotation = 3).toList())
    }
}
