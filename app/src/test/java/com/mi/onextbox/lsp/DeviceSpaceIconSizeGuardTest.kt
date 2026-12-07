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

    @Test fun oversizedIconsShrinkToTheStockBoxKeepingAspect() {
        assertEquals(84 to 84, DeviceSpaceIconSizeRules.clamp(2800, 2800, 3.5f))
        assertEquals(84 to 42, DeviceSpaceIconSizeRules.clamp(2800, 1400, 3.5f))
        assertEquals(42 to 84, DeviceSpaceIconSizeRules.clamp(1400, 2800, 3.5f))
        assertEquals(84 to 84, DeviceSpaceIconSizeRules.clamp(-1, -1, 3.5f))
    }

    @Test fun onlyDevicePanelIconsOfSystemUiAreTargeted() {
        val ui = "com.android.systemui"
        for (name in listOf("icon_separate_default_watch", "icon_separate_default", "icon_separate_default_ear",
            "icon_headset_box", "ear_left", "icon_pad_in_use", "icon_phone_not_in_use", "icon_pc_disabled_not_in_use",
            "icon_cross_device_connectivity")) {
            assertTrue(name, DeviceSpaceIconSizeRules.isDeviceIcon(ui, name))
        }
        for (name in listOf("status_bar_qs_wifi_active", "qs_vpn", "ic_keyboard_black_24dp", "oplus_qs_shutdown_tile_icon")) {
            assertFalse(name, DeviceSpaceIconSizeRules.isDeviceIcon(ui, name))
        }
        assertFalse(DeviceSpaceIconSizeRules.isDeviceIcon("android", "icon_separate_default_watch"))
        assertFalse(DeviceSpaceIconSizeRules.isDeviceIcon(ui, null))
    }

    @Test fun guardSitsOnTheResourceLoaderAndOnlyWrapsTheThemeDrawable() {
        val guard = source("DeviceSpaceIconSizeGuard")
        assertTrue(source("SystemUiHooker").contains("DeviceSpaceIconSizeGuard.hook()"))
        assertTrue(guard.contains("\"android.content.res.ResourcesImpl\""))
        assertTrue(guard.contains("\"loadDrawable\""))
        assertTrue(guard.contains(": DrawableWrapper(drawable)"))
        assertTrue(guard.contains("drawable is ClampedIcon"))
        assertTrue(guard.contains("isOversized(width, height, density)) return null"))
        assertFalse(guard.contains("import android.widget.ImageView"))
        assertTrue(guard.contains("HotReloadLifecycle.register(KEY, detach ="))
    }
}
