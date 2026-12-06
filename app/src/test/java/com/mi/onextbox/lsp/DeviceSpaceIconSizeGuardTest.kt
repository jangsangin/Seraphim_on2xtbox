package com.mi.onextbox.lsp

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DeviceSpaceIconSizeGuardTest {
    private fun source(name: String) = listOf(File("src/main/java/com/mi/onextbox/lsp/$name.kt"),
        File("app/src/main/java/com/mi/onextbox/lsp/$name.kt")).first { it.isFile }.readText()

    @Test fun stockAndProductSizedIconsAreLeftAlone() {
        for (density in listOf(1f, 2.75f, 3.5f)) {
            val stock = Math.round(24 * density)
            assertFalse(DeviceSpaceIconSizeRules.isOversized(stock, stock, density))
            val image = Math.round(72 * density)
            assertFalse(DeviceSpaceIconSizeRules.isOversized(image, image, density))
        }
    }

    @Test fun brokenThemeIconsAreDetectedOnEitherAxis() {
        val density = 3.5f
        val huge = Math.round(800 * density)
        assertTrue(DeviceSpaceIconSizeRules.isOversized(huge, huge, density))
        assertTrue(DeviceSpaceIconSizeRules.isOversized(huge, Math.round(24 * density), density))
        assertTrue(DeviceSpaceIconSizeRules.isOversized(Math.round(24 * density), huge, density))
    }

    @Test fun fixedLayoutSizeWinsOverStockFallback() {
        assertEquals(120, DeviceSpaceIconSizeRules.box(120, 3f))
        assertEquals(72, DeviceSpaceIconSizeRules.box(-2, 3f)) // wrap_content
        assertEquals(72, DeviceSpaceIconSizeRules.box(-1, 3f)) // match_parent
        assertEquals(72, DeviceSpaceIconSizeRules.box(null, 3f))
    }

    @Test fun onlyDevicePluginHierarchyIsTargeted() {
        assertTrue(DeviceSpaceIconSizeRules.isDeviceSpaceClass("com.oplus.deviceplugin.sdk.ui.view.separatecardview.SquareDeviceCardView"))
        assertTrue(DeviceSpaceIconSizeRules.isDeviceSpaceClass("com.oplus.deviceplugin.sdk.ui.view.CustomConstraintLayout"))
        assertFalse(DeviceSpaceIconSizeRules.isDeviceSpaceClass("com.android.systemui.qs.QSPanel"))
        assertFalse(DeviceSpaceIconSizeRules.isDeviceSpaceClass("android.widget.ImageView"))
    }

    @Test fun guardConstrainsTheViewWithoutReplacingTheDrawableAndIsReversible() {
        val guard = source("DeviceSpaceIconSizeGuard")
        assertTrue(source("SystemUiHooker").contains("DeviceSpaceIconSizeGuard.hook()"))
        assertTrue(guard.contains("\"setImageDrawable\""))
        assertTrue(guard.contains("\"setImageResource\""))
        assertFalse(guard.contains("setImageDrawable(")) // never swaps the theme drawable
        assertFalse(guard.contains("setLayoutParams"))
        assertTrue(guard.contains("ImageView.ScaleType.FIT_CENTER"))
        assertTrue(guard.contains("HotReloadLifecycle.register(KEY, detach ="))
        assertTrue(guard.contains("forEach(::restore)"))
        assertTrue(guard.contains("removeOnAttachStateChangeListener"))
    }
}
