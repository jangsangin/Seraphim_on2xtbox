package com.mi.onextbox.lsp

import dev.glass.soundbar.GlassOpticalParams
import dev.glass.soundbar.LiquidGlassFeature
import dev.glass.soundbar.PanelSettings
import com.mi.onextbox.ui.screens.FeaturePageMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorGlassPagesTest {
    private fun rows(settings: PanelSettings, mode: FeaturePageMode) =
        ColorGlassPages(settings, night = false) { id, args -> "$id${args.toList()}" }.rows(mode)

    /** What the store holds after [settings] was saved over the defaults, read back the way hooks read it. */
    private fun stored(settings: PanelSettings): PanelSettings {
        val values = PanelSettings.changes(base, settings).filterValues { it != null }
        return PanelSettings.fromPreferences(values + (PanelSettings.MASTER_KEY to true))
    }

    private val base = PanelSettings.fromPreferences(mapOf(PanelSettings.MASTER_KEY to true))
    private val rich = base.copy(liquidGlassMaterial = true, controlCenterLiquidGlass = true,
        showCollapsedVolumePercentage = true, showControlCenterVolumePercentage = true)
        .withSavedOpticalPreset(name = "mine", params = GlassOpticalParams(rimScale = 1.5f), id = "a")
        .let { s -> LiquidGlassFeature.entries.fold(s) { all, f -> all.withFeatureConfig(f, s) } }

    private fun results(row: GlassRow): List<PanelSettings> = when (row) {
        is GlassRow.Toggle -> listOf(row.update(!row.checked))
        is GlassRow.Slider -> listOf(row.range.first, row.range.last).map(row.update)
        is GlassRow.Choice -> row.labels.indices.map(row.update)
        is GlassRow.Color -> listOf(row.update(0x80112233.toInt()), row.update(null))
        is GlassRow.Action -> listOf(row.update())
        is GlassRow.TextInput -> listOf(row.update("새 프리셋"))
        is GlassRow.Section, is GlassRow.Page, is GlassRow.HeadsUpTest -> emptyList()
    }

    @Test fun everyChangeReachesTheStoreAndComesBackUnchanged() {
        for (settings in listOf(base, rich)) for (mode in ColorGlassPages.pages) for (row in rows(settings, mode))
            results(row).forEach { next -> assertEquals("$mode ${(row as? GlassRow.Slider)?.key}", next, stored(next)) }
    }

    @Test fun everyRowShowsTheValueItWasSetTo() {
        for (settings in listOf(base, rich)) for (mode in ColorGlassPages.pages) for (row in rows(settings, mode)) when (row) {
            is GlassRow.Toggle -> {
                val next = rows(row.update(!row.checked), mode).filterIsInstance<GlassRow.Toggle>().single { it.key == row.key }
                assertEquals("$mode ${row.key}", !row.checked, next.checked)
            }
            is GlassRow.Slider -> if (row.enabled) for (value in listOf(row.range.first, row.range.last)) {
                val next = rows(row.update(value), mode).filterIsInstance<GlassRow.Slider>().single { it.key == row.key }
                assertEquals("$mode ${row.key}", value, next.value)
            }
            is GlassRow.Color -> {
                val next = rows(row.update(0x80112233.toInt()), mode).filterIsInstance<GlassRow.Color>().single { it.key == row.key }
                assertEquals("$mode ${row.key}", 0x80112233.toInt(), next.color)
            }
            else -> Unit
        }
    }

    @Test fun slidersStayInRangeAndResetToTheirDefault() {
        for (mode in ColorGlassPages.pages) for (row in rows(rich, mode)) if (row is GlassRow.Slider) {
            assertTrue("$mode ${row.key}", row.value in row.range && row.default in row.range)
            val reset = rows(row.update(row.reset), mode).filterIsInstance<GlassRow.Slider>().single { it.key == row.key }
            assertEquals("$mode ${row.key}", row.default, reset.value)
        }
    }

    @Test fun rowKeysAreUniqueOnEachPageAndEveryPageIsReachable() {
        for (settings in listOf(base, rich)) for (mode in ColorGlassPages.pages) {
            val keys = rows(settings, mode).mapNotNull { row -> when (row) {
                is GlassRow.Toggle -> row.key; is GlassRow.Slider -> row.key; is GlassRow.Choice -> row.key
                is GlassRow.Color -> row.key; is GlassRow.Action -> row.key; is GlassRow.TextInput -> row.key
                is GlassRow.Page -> row.mode.name; is GlassRow.Section, is GlassRow.HeadsUpTest -> null
            } }
            assertTrue("$mode", keys.isNotEmpty())
            assertEquals("$mode", keys.distinct(), keys)
        }
        val linked = ColorGlassPages.pages.flatMap { rows(base, it) }.mapNotNull {
            (it as? GlassRow.Page)?.mode ?: (it as? GlassRow.Toggle)?.page
        }.toSet()
        assertEquals(ColorGlassPages.subPages.toSet(), linked)
    }

    @Test fun ownGlassChangesOnlyItsFeature() {
        val own = base.withFeatureConfig(LiquidGlassFeature.LAUNCHER, base)
        val slider = rows(own, FeaturePageMode.GlassLauncher).filterIsInstance<GlassRow.Slider>().single { it.key == "optic_rim" }
        val next = slider.update(150)
        assertEquals(1.5f, next.forFeature(LiquidGlassFeature.LAUNCHER).effectiveOpticalParams().rimScale, 0f)
        assertEquals(1f, next.forFeature(LiquidGlassFeature.RECENTS).effectiveOpticalParams().rimScale, 0f)
        assertEquals(1f, next.effectiveOpticalParams().rimScale, 0f)
        val off = rows(next, FeaturePageMode.GlassLauncher).filterIsInstance<GlassRow.Toggle>().single { it.key == "own_glass" }.update(false)
        assertFalse(off.hasFeatureOverride(LiquidGlassFeature.LAUNCHER))
    }

    @Test fun masterSwitchDecidesAndUnrelatedKeysAreIgnored() {
        assertFalse(PanelSettings.fromPreferences(emptyMap<String, Any?>()).enabled)
        val settings = PanelSettings.fromPreferences(mapOf(PanelSettings.MASTER_KEY to true, "left_side" to true))
        assertTrue(settings.enabled)
        assertFalse(settings.leftSide)
        assertEquals(mapOf(PanelSettings.PREFIX + "left_side" to true), PanelSettings.changes(base, base.copy(leftSide = true)))
        assertEquals(mapOf(PanelSettings.PREFIX + "left_side" to null), PanelSettings.changes(base.copy(leftSide = true), base))
        assertNotEquals(base, base.copy(leftSide = true))
    }

    /** 리노's setup is what a fresh install shows. A stored value wins, also when it is the old default. */
    @Test fun freshInstallStartsWithTheChosenLook() {
        assertEquals(PanelSettings.DEFAULTS.copy(enabled = true), base)
        assertTrue(base.controlCenterLiquidGlass && base.launcherLiquidGlass && base.mochiAdaptive)
        assertEquals(0f, base.shadeOverlayOpacity, 0f)
        assertEquals(0.8f, base.mochiGlassStrength, 0f)
        assertTrue(base.hasFeatureOverride(LiquidGlassFeature.CONTROL_CENTER))
        assertEquals(1.4f, base.forFeature(LiquidGlassFeature.CONTROL_CENTER).effectiveOpticalParams().saturationScale, 0f)
        val off = base.copy(launcherLiquidGlass = false, scopedGlassConfigs = "", shadeBlurScale = 0.5f)
        assertEquals(off, stored(off))
        assertTrue(PanelSettings.changes(off, base).values.all { it == null })
    }

    @Test fun onlyTheRetiredGlassIsHandedOver() {
        assertTrue(RetiredSoftLightGlass.owns("onextbox.activation.v1:soft-light:host-programs:0"))
        assertTrue(RetiredSoftLightGlass.owns("systemui:activation:systemui:qs-glass-compiled-program"))
        assertFalse(RetiredSoftLightGlass.owns("onextbox.systemui.v1:systemui:qs-tile-corner"))
        assertFalse(RetiredSoftLightGlass.owns("onextbox.colorglass.v1:0"))
    }
}
