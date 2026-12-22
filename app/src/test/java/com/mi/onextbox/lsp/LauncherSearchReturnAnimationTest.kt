package com.mi.onextbox.lsp

import com.mi.onextbox.lsp.LauncherSearchReturnAnimation.Target
import com.mi.onextbox.lsp.LauncherSearchReturnAnimation.choose
import org.junit.Assert.assertEquals
import org.junit.Test

class LauncherSearchReturnAnimationTest {
    @Test fun barIsUsedOnlyWhenTheLauncherFoundNothing() {
        assertEquals(Target.BAR, choose(nativeFound = false, widgetReady = false, barReady = true, sameCloseToBar = false))
        assertEquals(Target.NATIVE, choose(nativeFound = true, widgetReady = false, barReady = true, sameCloseToBar = false))
    }

    @Test fun theWidgetThatOpenedGoogleWinsOverTheBar() {
        assertEquals(Target.WIDGET, choose(nativeFound = false, widgetReady = true, barReady = true, sameCloseToBar = false))
        assertEquals(Target.WIDGET, choose(nativeFound = false, widgetReady = true, barReady = false, sameCloseToBar = false))
    }

    @Test fun oneCloseKeepsReturningToTheBar() {
        // The launcher clears its opener on the first question and then finds the Google icon.
        assertEquals(Target.BAR, choose(nativeFound = true, widgetReady = false, barReady = true, sameCloseToBar = true))
    }

    @Test fun missingBarKeepsTheStockAnimation() {
        assertEquals(Target.NATIVE, choose(nativeFound = false, widgetReady = false, barReady = false, sameCloseToBar = false))
        assertEquals(Target.NATIVE, choose(nativeFound = true, widgetReady = false, barReady = false, sameCloseToBar = true))
    }
}
