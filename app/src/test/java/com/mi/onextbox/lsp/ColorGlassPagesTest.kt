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
        val values = PanelSettings.changes(PanelSettings(), settings).filterValues { it != null }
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
        is GlassRow.Section, is GlassRow.Page, is GlassRow.HeadsUpTest, is GlassRow.Import -> emptyList()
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
                is GlassRow.Page -> row.mode.name; is GlassRow.Import -> row.key; is GlassRow.Section, is GlassRow.HeadsUpTest -> null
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

    @Test fun importedSettingsMatchTheOriginalApp() {
        val values = ColorGlassImport.parse("""<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
            <map>
                <boolean name="configured" value="true" />
                <boolean name="enabled" value="false" />
                <boolean name="control_center_liquid_glass" value="true" />
                <float name="shade_blur_scale" value="0.12" />
                <int name="glass_corner_radius_dp" value="24" />
                <int name="media_icon_color" value="-16776961" />
                <string name="ios27_saved_presets">a&#9;내 &lt;프리셋&gt;&#10;b</string>
            </map>""")
        val read = PanelSettings.fromValues(values)
        assertEquals(0.12f, read.shadeBlurScale, 0f)
        assertEquals("a\t내 <프리셋>\nb", read.ios27SavedPresets)
        assertEquals(24 to -16776961, read.glassCornerRadiusDp to read.mediaIconColor)
        // The page's own master switch stays as it is.
        assertEquals(read.copy(enabled = true), stored(read))
    }

    @Test fun exportedFileKeepsEveryOption() {
        val json = checkNotNull(javaClass.getResource("/colorglass/colorglass-config.json")).readText()
        val values = ColorGlassImport.parseJson(json)
        // Colours that are not set are null in the file. Everything else that the page stores must be there.
        assertEquals(emptySet<String>(), PanelSettings().toValues().filterValues { it != null }.keys - values.keys)
        val read = PanelSettings.fromValues(values)
        val kept = stored(read)
        assertEquals(read, kept)
        assertEquals(values, kept.toValues().filterValues { it != null })
        assertEquals(0f to 0.2f, kept.shadeBlurScale to kept.shadeBackdropOpacity)
        assertEquals(120, kept.glassBlurFps)
        val controlCentre = kept.forFeature(LiquidGlassFeature.CONTROL_CENTER).effectiveOpticalParams()
        assertEquals(listOf(1f, 1.4f, 0.6f), listOf(controlCentre.blurRadius.toFloat(), controlCentre.saturationScale, controlCentre.rimScale))
    }

    @Test fun appImportIsOfferedOnlyWhenTheOriginalIsInstalled() {
        val offered = ColorGlassPages.pages.filter { mode ->
            ColorGlassPages(base, night = false, importable = true) { id, _ -> "$id" }.rows(mode).any { it is GlassRow.Import && !it.fromFile }
        }
        assertEquals(listOf(FeaturePageMode.SoftLightGlass), offered)
        assertTrue(rows(base, FeaturePageMode.SoftLightGlass).none { it is GlassRow.Import && !it.fromFile })
    }

    @Test fun onlyTheRetiredGlassIsHandedOver() {
        assertTrue(RetiredSoftLightGlass.owns("onextbox.activation.v1:soft-light:host-programs:0"))
        assertTrue(RetiredSoftLightGlass.owns("systemui:activation:systemui:qs-glass-compiled-program"))
        assertFalse(RetiredSoftLightGlass.owns("onextbox.systemui.v1:systemui:qs-tile-corner"))
        assertFalse(RetiredSoftLightGlass.owns("onextbox.colorglass.v1:0"))
    }
}
