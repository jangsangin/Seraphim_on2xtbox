package com.mi.onextbox.lsp

import org.junit.Assert.*
import org.junit.Test

/** ColorOS 17.99 Fluid Cloud plugin moved its obfuscated classes into the r8 package. */
class FluidCloudPluginLayoutTest {
    @Test fun builderOwnersKeepLegacyFirstThenR8() {
        assertEquals(listOf("com.heytap.log.nx.obus.a", "com.oplus.systemui.plugins.r8.t41"),
            FluidCloudExpandedMaterialRules.BUILDER_OWNERS)
    }

    @Test fun blurModeOwnersCoverBothLayouts() {
        assertEquals(listOf("com.oplus.systemui.plugins.seedling.util.d", "com.oplus.systemui.plugins.r8.b50"),
            FluidCloudExpandedMaterialRules.blurModeOwners(true))
        assertEquals(listOf("com.oplus.systemui.plugins.seedling.util.e"),
            FluidCloudExpandedMaterialRules.blurModeOwners(false))
    }

    @Test fun r8CallersReplaceLegacyCallers() {
        val legacy = FluidCloudExpandedMaterialRules.builderCallers(false).toMap()
        val r8 = FluidCloudExpandedMaterialRules.builderCallers(true).toMap()
        assertEquals(listOf("u"), legacy["com.oplus.systemui.plugins.seedling.card.ui.view.InstantContainer"])
        assertEquals(listOf("v"), r8["com.oplus.systemui.plugins.seedling.card.ui.view.InstantContainer"])
        assertTrue("com.oplus.systemui.plugins.r8.jk" in r8)
        assertFalse("com.oplus.systemui.plugins.seedling.capsule.g" in r8)
    }

    @Test fun miniBackgroundHasR8Fallback() {
        val r8 = FluidCloudMaterialRules.MINI_BACKGROUNDS.last()
        assertEquals("com.oplus.systemui.plugins.r8.su0", r8.className)
        assertEquals("c", r8.branchField)
        assertEquals("d", r8.pageField)
        assertEquals(FluidCloudMaterialRules.MINI_BACKGROUND, FluidCloudMaterialRules.MINI_BACKGROUNDS.first().className)
    }

    @Test fun templateWrappersSplitByLayout() {
        val r8 = FluidCloudMaterialRules.TEMPLATE_WRAPPERS.filter { it.r8 }
        assertEquals(setOf("kc1", "by0", "j00"), r8.map { it.className.substringAfterLast('.') }.toSet())
        assertTrue(r8.all { it.configMethod == "o" })
        assertEquals(1, r8.count { it.seedling })
        val legacy = FluidCloudMaterialRules.TEMPLATE_WRAPPERS.filterNot { it.r8 }
        assertTrue(legacy.all { it.configMethod == "p" && it.flagMethod == "t" })
        assertTrue(FluidCloudMaterialRules.TEMPLATE_WRAPPERS.filter { it.seedling }.all { it.flagMethod != null })
    }
}
