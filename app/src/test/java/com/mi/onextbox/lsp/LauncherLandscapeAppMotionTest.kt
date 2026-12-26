package com.mi.onextbox.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
