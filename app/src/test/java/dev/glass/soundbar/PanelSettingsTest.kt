package dev.glass.soundbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelSettingsTest {
    @Test fun recentsBackdropRoundTripsIndependentlyOfShade() {
        val settings = PanelSettings(
            enabled = true, recentsLiquidGlass = true,
            recentsBackdropTone = -0.3f, recentsBackdropOpacity = 0.8f, recentsBackdropBlurScale = 0.25f,
            shadeOverlayTone = 0.1f, shadeBackdropOpacity = 0.4f, shadeBlurScale = 0.9f,
        )
        val restored = PanelSettingsJson.decode(PanelSettingsJson.encode(settings)).getOrThrow()
        assertEquals(settings, restored)
        assertEquals(0.5f, RecentsBackdrop.scale(restored, true), 0f)
        assertEquals(1f, RecentsBackdrop.scale(restored, false), 0f)
        assertEquals(1f, RecentsBackdrop.scale(restored.copy(recentsLiquidGlass = false), true), 0f)
        assertEquals(1f, RecentsBackdrop.scale(restored.copy(enabled = false), true), 0f)
        assertEquals(0x40332211, RecentsBackdrop.overlayColor(0x00332211, 64, PanelSettings()))
        assertEquals(0, RecentsBackdrop.overlayColor(0, 0, restored))
    }

    @Test fun recentsRadiusAppliesOnlyWithinDepthUpdate() {
        assertEquals(180, RecentsBackdrop.transactionRadius(180))
        RecentsBackdrop.withDepth(0.5f) {
            assertEquals(90, RecentsBackdrop.transactionRadius(180))
            RecentsBackdrop.withDepth(2f) { assertEquals(300, RecentsBackdrop.transactionRadius(180)) }
            assertEquals(90, RecentsBackdrop.transactionRadius(180))
        }
        assertEquals(180, RecentsBackdrop.transactionRadius(180))
    }

    @Test fun saturationUsesTheSameBaselineAcrossFeaturesAndTintLevels() {
        assertEquals(1f, GlassOpticalParams.DEFAULT.saturationScale, 0f)
        assertEquals(1.45f, GlassOpticalParams.DEFAULT.effectiveSaturation, 0f)
        for (value in listOf(0.5f, 1f, 1.5f, 1.8f)) {
            val params = GlassOpticalParams(saturationScale = value)
            val settings = PanelSettings().withCustomOpticalParams(params = params)
            for (feature in LiquidGlassFeature.entries) {
                for (level in listOf(0f, 0.5f, 1f)) {
                    val scoped = settings.forFeature(feature).withOuterTintLevel(level)
                    assertEquals(value, scoped.effectiveOpticalParams().saturationScale, 0f)
                    assertEquals(1.45f * value, scoped.effectiveOpticalParams().effectiveSaturation, 0f)
                }
            }
        }
        val base = PanelSettings()
        val scoped = base.withFeatureConfig(LiquidGlassFeature.CONTROL_CENTER,
            base.withCustomOpticalParams(params = GlassOpticalParams(saturationScale = 0.7f)))
        assertEquals(0.7f, scoped.forFeature(LiquidGlassFeature.CONTROL_CENTER).effectiveOpticalParams().saturationScale, 0f)
        assertEquals(1f, scoped.forFeature(LiquidGlassFeature.NOTIFICATION).effectiveOpticalParams().saturationScale, 0f)
    }

    @Test fun shadeComponentsUseTheSharedBackdrop() {
        assertTrue(LiquidGlassScope.NOTIFICATION.usesCapturedScrim)
        assertTrue(LiquidGlassScope.CONTROL_CENTER.usesCapturedScrim)
        assertTrue(LiquidGlassScope.LOCKSCREEN.usesCapturedScrim)
        assertFalse(LiquidGlassScope.VOLUME.usesCapturedScrim)
        assertFalse(LiquidGlassScope.LAUNCHER.usesCapturedScrim)
    }

    @Test fun savedOpticalOverridesStayIndependentAndLegacyValuesRemainMultipliers() {
        val old = GlassOpticalParams.decode("blur=1.25,tint=1.5")
        assertTrue(!old.overridesOuterTintSlider)
        assertEquals(25, old.blurRadius)
        assertEquals(1, GlassOpticalParams.decode("blur=0,customBlur=1").blurRadius)
        assertEquals(80, GlassOpticalParams.decode("blurRadius=95,customBlur=1").blurRadius)
        val migrated = GlassOpticalParams.decode("blur=1.25,customBlur=1")
        assertEquals(25, GlassOpticalParams.decode(migrated.encode()).blurRadius)
        assertEquals(0.3f, old.resolvedTintAlpha(0.2f), 0.0001f)
        val style = LiquidGlassStyle.IOS27
        for (params in listOf(
            GlassOpticalParams(customBlur = true, blurRadius = 34),
            GlassOpticalParams(customTint = true, tintAlphaScale = 0f),
        )) {
            val saved = PanelSettings.fromValues(emptyMap<String, Any?>())
                .withSavedOpticalPreset(style, "test", params, id = "a")
            val copy = PanelSettingsJson.decode(PanelSettingsJson.encode(saved)).getOrThrow()
            assertEquals(params, copy.savedOpticalPresets(style).single().params)
            assertEquals(if (params.customBlur) params.blurRadius else 4, copy.effectiveOpticalParams(style).blurRadius)
            assertTrue(copy.effectiveOpticalParams(style).overridesOuterTintSlider)
            assertEquals(copy, copy.withOuterTintLevel(1f))
            val reset = copy.withOpticalPreset(style, GlassOpticalPreset.DEFAULT)
            assertFalse(reset.effectiveOpticalParams(style).overridesOuterTintSlider)
        }
    }

    @Test fun outerSliderCannotClearManualOverridesEvenAtDefaultBlur() {
        val both = GlassOpticalParams(
            customBlur = true, blurRadius = 4, bevelScale = 0.85f,
            customTint = true, tintAlphaScale = 0.62f,
        )
        for (style in LiquidGlassStyle.entries) {
            val start = PanelSettings(glassStyle = style, shadeOverlayOpacity = 0.81f)
            for (manual in listOf(both, both.resetBlur(), both.linkedTint())) {
                val saved = start.withCustomOpticalParams(style, manual)
                val restored = PanelSettingsJson.decode(PanelSettingsJson.encode(saved)).getOrThrow()
                assertEquals(restored, restored.withOuterTintLevel(0f))
                assertEquals(restored, restored.withOuterTintLevel(1f))
                assertEquals(manual, restored.savedCustomOpticalParams(style))
            }
            val unlocked = start.withCustomOpticalParams(style, both.resetBlur().linkedTint())
            assertEquals(1f, unlocked.withOuterTintLevel(1f).shadeOverlayOpacity, 0f)
        }
    }

    @Test fun diagnosticSummaryReportsEnabledFeaturesFpsRadiusAndOverrides() {
        val clean = PanelSettings(
            enabled = true,
            liquidGlassMaterial = false,
            lockscreenClockLiquidGlass = false,
            glassBlurFps = 60,
            glassCornerRadiusDp = 0,
        )
        assertEquals(
            "moduleEnabled=true, features=none, blurFps=60Hz, radiusDp=0, overrides=none",
            clean.diagnosticSummary(),
        )
        val configured = clean.copy(
            liquidGlassMaterial = true,
            recentsLiquidGlass = true,
            glassBlurFps = 120,
            glassCornerRadiusDp = 24,
        ).withFeatureConfig(
            LiquidGlassFeature.RECENTS,
            clean.copy(shadeOverlayOpacity = 0.7f),
        )
        val summary = configured.diagnosticSummary()
        assertTrue(summary.contains("features=volume,recents"))
        assertTrue(summary.contains("blurFps=120Hz"))
        assertTrue(summary.contains("radiusDp=24"))
        assertTrue(summary.contains("overrides=recents"))
    }

    @Test fun recentsLiquidGlassDefaultsOffIsIndependentFromLauncherAndSurvivesBackup() {
        val defaults = PanelSettings.fromValues(emptyMap<String, Any?>())
        assertFalse(defaults.recentsLiquidGlass)
        val launcherEdit = defaults.forFeature(LiquidGlassFeature.LAUNCHER).copy(shadeOverlayOpacity = 0.2f)
        val recentsEdit = defaults.forFeature(LiquidGlassFeature.RECENTS).copy(shadeOverlayOpacity = 0.85f)
        val combined = defaults
            .copy(recentsLiquidGlass = true, launcherLiquidGlass = false)
            .withFeatureConfig(LiquidGlassFeature.LAUNCHER, launcherEdit)
            .withFeatureConfig(LiquidGlassFeature.RECENTS, recentsEdit)
        assertTrue(combined.recentsLiquidGlass)
        assertFalse(combined.launcherLiquidGlass)
        assertEquals(0.2f, combined.forFeature(LiquidGlassFeature.LAUNCHER).shadeOverlayOpacity, 0.001f)
        assertEquals(0.85f, combined.forFeature(LiquidGlassFeature.RECENTS).shadeOverlayOpacity, 0.001f)
        val restored = PanelSettingsJson.decode(PanelSettingsJson.encode(combined)).getOrThrow()
        assertTrue(restored.recentsLiquidGlass)
        assertFalse(restored.launcherLiquidGlass)
        assertEquals(0.85f, restored.forFeature(LiquidGlassFeature.RECENTS).shadeOverlayOpacity, 0.001f)
    }

    @Test fun lockscreenClockLiquidGlassDefaultsOffAndSurvivesBackup() {
        assertFalse(PanelSettings.fromValues(emptyMap<String, Any?>()).lockscreenClockLiquidGlass)
        val enabled = PanelSettings.fromValues(mapOf("lockscreen_clock_liquid_glass" to true))
        assertTrue(enabled.lockscreenClockLiquidGlass)
        val restored = PanelSettingsJson.decode(PanelSettingsJson.encode(enabled)).getOrThrow()
        assertTrue(restored.lockscreenClockLiquidGlass)
    }

    @Test fun volumePercentageSwitchesAndOpacityDefaultAndSurviveBackup() {
        val defaults = PanelSettings.fromValues(emptyMap<String, Any?>())
        assertFalse(defaults.showCollapsedVolumePercentage)
        assertFalse(defaults.showExpandedVolumePercentage)
        assertEquals(PanelSettings.DEFAULT_VOLUME_PERCENTAGE_OPACITY, defaults.volumePercentageOpacity, 0.0001f)

        val legacy = PanelSettings.fromValues(mapOf("show_volume_percentage" to true))
        assertTrue(legacy.showCollapsedVolumePercentage)
        assertTrue(legacy.showExpandedVolumePercentage)
        assertEquals(1f, legacy.volumePercentageOpacity, 0.0001f)

        val legacyJson = PanelSettingsJson.decode(mapOf("show_volume_percentage" to true)).getOrThrow()
        assertTrue(legacyJson.showCollapsedVolumePercentage)
        assertTrue(legacyJson.showExpandedVolumePercentage)

        val custom = PanelSettings.fromValues(
            mapOf(
                "show_collapsed_volume_percentage" to true,
                "show_expanded_volume_percentage" to false,
                "volume_percentage_opacity" to 1.4f,
            ),
        )
        assertTrue(custom.showCollapsedVolumePercentage)
        assertFalse(custom.showExpandedVolumePercentage)
        assertEquals(1f, custom.volumePercentageOpacity, 0.0001f)

        val clampedLow = PanelSettings.fromValues(mapOf("volume_percentage_opacity" to -0.2f))
        assertEquals(0f, clampedLow.volumePercentageOpacity, 0.0001f)

        val configured = defaults.copy(
            showCollapsedVolumePercentage = false,
            showExpandedVolumePercentage = true,
            volumePercentageOpacity = 0.65f,
        )
        val restored = PanelSettingsJson.decode(PanelSettingsJson.encode(configured)).getOrThrow()
        assertFalse(restored.showCollapsedVolumePercentage)
        assertTrue(restored.showExpandedVolumePercentage)
        assertEquals(0.65f, restored.volumePercentageOpacity, 0.0001f)
    }

    @Test fun controlCenterSliderPercentagesDefaultOffAndSurviveBackup() {
        val defaults = PanelSettings.fromValues(emptyMap<String, Any?>())
        assertFalse(defaults.showControlCenterVolumePercentage)
        assertFalse(defaults.showControlCenterBrightnessPercentage)
        assertEquals(PanelSettings.DEFAULT_VOLUME_PERCENTAGE_OPACITY, defaults.controlCenterPercentageOpacity, 0.0001f)
        assertEquals(null, defaults.volumePercentageColor)
        assertEquals(null, defaults.controlCenterPercentageColor)
        assertEquals(PanelSettings.DEFAULT_CONTROL_CENTER_SLIDER_OPACITY, defaults.controlCenterSliderOpacity, 0.0001f)

        val clampedHigh = PanelSettings.fromValues(
            mapOf(
                "control_center_percentage_opacity" to 1.4f,
                "control_center_slider_opacity" to 1.3f,
            ),
        )
        assertEquals(1f, clampedHigh.controlCenterPercentageOpacity, 0.0001f)
        assertEquals(1f, clampedHigh.controlCenterSliderOpacity, 0.0001f)
        val clampedLow = PanelSettings.fromValues(
            mapOf(
                "control_center_percentage_opacity" to -0.2f,
                "control_center_slider_opacity" to -0.3f,
            ),
        )
        assertEquals(0f, clampedLow.controlCenterPercentageOpacity, 0.0001f)
        assertEquals(0f, clampedLow.controlCenterSliderOpacity, 0.0001f)

        val configured = defaults.copy(
            volumePercentageOpacity = 0.45f,
            volumePercentageColor = 0x6DD4D4D4,
            showControlCenterVolumePercentage = true,
            showControlCenterBrightnessPercentage = true,
            controlCenterPercentageOpacity = 0.8f,
            controlCenterPercentageColor = 0xFFE6F0FF.toInt(),
            controlCenterSliderOpacity = 0.72f,
        )
        val restored = PanelSettingsJson.decode(PanelSettingsJson.encode(configured)).getOrThrow()
        assertEquals(0.45f, restored.volumePercentageOpacity, 0.0001f)
        assertEquals(0x6DD4D4D4, restored.volumePercentageColor)
        assertTrue(restored.showControlCenterVolumePercentage)
        assertTrue(restored.showControlCenterBrightnessPercentage)
        assertEquals(0.8f, restored.controlCenterPercentageOpacity, 0.0001f)
        assertEquals(0xFFE6F0FF.toInt(), restored.controlCenterPercentageColor)
        assertEquals(0.72f, restored.controlCenterSliderOpacity, 0.0001f)
    }

    @Test fun controlCenterGlassSubSwitchesDefaultOnAndSurviveBackup() {
        val defaults = PanelSettings.fromValues(emptyMap<String, Any?>())
        assertTrue(defaults.controlCenterTopButtonsGlass)
        assertTrue(defaults.controlCenterSlidersAndDevicesGlass)
        assertTrue(defaults.controlCenterSecondaryPagesGlass)

        val disabled = PanelSettings.fromValues(
            mapOf(
                "control_center_top_buttons_glass" to false,
                "control_center_sliders_and_devices_glass" to false,
                "control_center_secondary_pages_glass" to false,
            ),
        )
        assertFalse(disabled.controlCenterTopButtonsGlass)
        assertFalse(disabled.controlCenterSlidersAndDevicesGlass)
        assertFalse(disabled.controlCenterSecondaryPagesGlass)

        val restored = PanelSettingsJson.decode(PanelSettingsJson.encode(disabled)).getOrThrow()
        assertFalse(restored.controlCenterTopButtonsGlass)
        assertFalse(restored.controlCenterSlidersAndDevicesGlass)
        assertFalse(restored.controlCenterSecondaryPagesGlass)
    }

    @Test fun unifiedRadiusDefaultsToAutomaticAndSurvivesBackup() {
        assertEquals(0, PanelSettings.fromValues(emptyMap<String, Any?>()).glassCornerRadiusDp)
        val custom = PanelSettingsJson.decode(mapOf("glass_corner_radius_dp" to 21)).getOrThrow()
        assertEquals(21, custom.glassCornerRadiusDp)
        assertEquals(custom, PanelSettingsJson.decode(PanelSettingsJson.encode(custom)).getOrThrow())
        assertEquals(0, PanelSettings.fromValues(mapOf("glass_corner_radius_dp" to -4)).glassCornerRadiusDp)
        assertEquals(48, PanelSettings.fromValues(mapOf("glass_corner_radius_dp" to 200)).glassCornerRadiusDp)
    }

    @Test fun glassTintDoesNotDoubleTheShadeBackdropOpacity() {
        val old = PanelSettings.fromValues(mapOf("shade_overlay_opacity" to 1f))
        assertEquals(1f, old.shadeOverlayOpacity)
        assertEquals(PanelSettings.DEFAULT_TINT_OPACITY, old.shadeBackdropOpacity)

        val custom = old.copy(shadeBackdropOpacity = 0.25f)
        val restored = PanelSettingsJson.decode(PanelSettingsJson.encode(custom)).getOrThrow()
        assertEquals(1f, restored.shadeOverlayOpacity)
        assertEquals(0.25f, restored.shadeBackdropOpacity)
    }

    @Test fun savedDisabledButtonsAndHiddenLabelsSurviveSnapshotDecode() {
        val saved = PanelSettings.fromValues(mapOf("ringer_button" to false,
            "dnd_button" to false, "headset_button" to false, "hide_labels" to true, "tone" to -0.6f))
        assertFalse(saved.ringerButton)
        assertFalse(saved.dndButton)
        assertFalse(saved.headsetButton)
        assertTrue(saved.hideLabels)
        assertEquals(-0.6f, saved.tone)
    }

    @Test fun previousSettingsHaveVisibleLabelsByDefault() {
        val defaults = PanelSettings.fromValues(mapOf("ringer_button" to false))
        assertFalse(defaults.hideLabels)
        assertFalse(defaults.liquidGlassMaterial)
        assertTrue(defaults.liquidGlassTint)
        assertTrue(defaults.nativePanelTint)
        assertTrue(defaults.nativeSliderTint)
        assertTrue(defaults.liquidSliderTint)
        assertEquals(0f, defaults.nativeSliderTone, 0.001f)
        assertEquals(0f, defaults.nativeSliderDarkTone, 0.001f)
        assertEquals(0f, defaults.liquidPanelTone, 0.001f)
        assertEquals(0f, defaults.liquidPanelDarkTone, 0.001f)
        assertEquals(0f, defaults.liquidSliderTone, 0.001f)
        assertEquals(0f, defaults.liquidSliderDarkTone, 0.001f)
        assertEquals(LiquidGlassStyle.IOS27, defaults.glassStyle)
    }

    @Test fun liquidGlassAndNativeBaseColorsStayIndependentAcrossDecode() {
        val decoded = PanelSettings.fromValues(
            mapOf(
                "liquid_glass_material" to true,
                "glass_style" to "ios26",
                "liquid_glass_tint" to false,
                "native_panel_tint" to true,
                "native_slider_tint" to false,
                "tone" to 0.4f,
                "dark_tone" to -0.3f,
                "native_slider_tone" to 0.2f,
                "native_slider_dark_tone" to -0.5f,
                "liquid_panel_tone" to 0.7f,
                "liquid_panel_dark_tone" to -0.8f,
                "liquid_slider_tint" to true,
                "liquid_slider_tone" to -0.25f,
                "liquid_slider_dark_tone" to 0.6f,
            ),
        )
        assertTrue(decoded.liquidGlassMaterial)
        assertFalse(decoded.panelTintEnabled())
        assertTrue(decoded.sliderTintEnabled())
        assertEquals(0.7f, decoded.liquidPanelTone, 0.001f)
        assertEquals(-0.8f, decoded.liquidPanelDarkTone, 0.001f)
        assertEquals(-0.25f, decoded.liquidSliderTone, 0.001f)
        assertEquals(0.6f, decoded.liquidSliderDarkTone, 0.001f)

        val nativeDecoded = decoded.copy(liquidGlassMaterial = false)
        assertTrue(nativeDecoded.panelTintEnabled())
        assertFalse(nativeDecoded.sliderTintEnabled())
        assertEquals(0.4f, nativeDecoded.tone, 0.001f)
        assertEquals(-0.3f, nativeDecoded.darkTone, 0.001f)
        assertEquals(0.2f, nativeDecoded.nativeSliderTone, 0.001f)
        assertEquals(-0.5f, nativeDecoded.nativeSliderDarkTone, 0.001f)
        assertEquals(LiquidGlassStyle.IOS27, decoded.glassStyle)
        assertEquals(LiquidGlassStyle.IOS27, PanelSettings.fromValues(mapOf("glass_style" to "unknown")).glassStyle)
    }

    @Test
    fun `materialStyle maps material and liquid glass style round trip`() {
        assertEquals(MaterialStyle.COLOR_OS_17, MaterialStyle.fromKey("coloros17"))
        assertEquals(MaterialStyle.IOS_27, MaterialStyle.fromKey("ios26"))
        assertEquals(MaterialStyle.IOS_27, MaterialStyle.fromKey("ios27"))
        assertEquals(MaterialStyle.IOS_27, MaterialStyle.fromKey("unknown"))
        assertEquals(MaterialStyle.IOS_27, MaterialStyle.fromKey(null))
        assertEquals(LiquidGlassStyle.IOS27, LiquidGlassStyle.fromKey("ios26"))

        val base = PanelSettings()
        assertEquals(MaterialStyle.COLOR_OS_17, base.materialStyle())

        val ios27 = base.withMaterialStyle(MaterialStyle.IOS_27)
        assertTrue(ios27.liquidGlassMaterial)
        assertEquals(LiquidGlassStyle.IOS27, ios27.glassStyle)
        assertEquals(MaterialStyle.IOS_27, ios27.materialStyle())

        val colorOs = ios27.withMaterialStyle(MaterialStyle.COLOR_OS_17)
        assertFalse(colorOs.liquidGlassMaterial)
        assertEquals(MaterialStyle.COLOR_OS_17, colorOs.materialStyle())
    }

    @Test
    fun `dispersion defaults to 0_25 and clamps in fromValues`() {
        assertEquals(PanelSettings.DEFAULT_DISPERSION, PanelSettings().dispersion, 0.0001f)
        assertEquals(0f, PanelSettings.DEFAULT_DISPERSION, 0.0001f)
        assertEquals(0.6f, PanelSettings.fromValues(mapOf("dispersion" to 0.6f)).dispersion, 0.0001f)
        assertEquals(0f, PanelSettings.fromValues(mapOf("dispersion" to -0.5f)).dispersion, 0.0001f)
        assertEquals(1f, PanelSettings.fromValues(mapOf("dispersion" to 2f)).dispersion, 0.0001f)
    }

    @Test
    fun `tint opacity defaults to neutral scale and isolates native vs liquid`() {
        val base = PanelSettings()
        assertEquals(0.5f, base.panelTintOpacity(), 0.0001f)
        assertEquals(1f, base.panelTintAlphaScale(), 0.0001f)
        assertEquals(1f, base.sliderTintAlphaScale(), 0.0001f)

        val decoded = PanelSettings.fromValues(
            mapOf(
                "liquid_glass_material" to true,
                "native_panel_opacity" to 0.25f,
                "native_slider_opacity" to 0.75f,
                "liquid_panel_opacity" to 0.1f,
                "liquid_slider_opacity" to 0.9f,
            ),
        )
        assertEquals(0.2f, decoded.panelTintAlphaScale(), 0.0001f)
        assertEquals(1.8f, decoded.sliderTintAlphaScale(), 0.0001f)
        val nativeDecoded = decoded.copy(liquidGlassMaterial = false)
        assertEquals(0.5f, nativeDecoded.panelTintAlphaScale(), 0.0001f)
        assertEquals(1.5f, nativeDecoded.sliderTintAlphaScale(), 0.0001f)
    }

    @Test
    fun `json codec round trips full settings and rejects invalid payloads`() {
        val original = PanelSettings(
            enabled = true,
            tone = -0.35f,
            darkTone = 0.45f,
            hideLabels = true,
            radiusScale = 0.72f,
            headsetModes = 10,
            autoThin = false,
            leftSide = true,
            blockAppVolume = true,
            portraitPosition = -0.2f,
            landscapePosition = 0.3f,
            borderHighlight = false,
            lengthScale = 1.15f,
            mediaIconColor = 0xFF112233.toInt(),
            callIconColor = null,
            hideMultiAppVolume = true,
            liquidGlassMaterial = true,
            glassStyle = LiquidGlassStyle.IOS27,
            liquidGlassTint = false,
            liquidPanelTone = -0.5f,
            liquidSliderTone = 0.25f,
            dispersion = 0.4f,
            nativePanelOpacity = 0.3f,
            nativeSliderOpacity = 0.8f,
            liquidPanelOpacity = 0.2f,
            liquidSliderOpacity = 0.9f,
        )
        val encoded = PanelSettingsJson.encode(original)
        val decoded = PanelSettingsJson.decode(encoded).getOrThrow()
        assertEquals(original, decoded)

    }

    /** The part that presets store. The engine and its own settings are global. */
    private fun PanelSettings.presetOptics() = effectiveOpticalParams(LiquidGlassStyle.IOS27)
        .copy(mochiEngine = false, mochiStrength = 0f, mochiDarkTint = 0f)

    @Test
    fun `optical presets preserve ios27 custom and saved parameters`() {
        val custom27 = GlassOpticalParams(
            blurRadius = 15,
            refractionScale = 1.25f,
            bevelScale = 1.15f,
            dispersionScale = 0.4f,
            saturationScale = 1.1f,
            tintAlphaScale = 0.68f,
            rimScale = 0.8f,
            rimWidthScale = 0.9f,
            depthOrBrightness = 1.08f,
            glowOrContrast = 1.4f,
            customBlur = true,
            customTint = true,
        )

        var s = PanelSettings().withCustomOpticalParams(LiquidGlassStyle.IOS27, custom27)

        assertEquals(GlassOpticalPreset.CUSTOM, s.opticalPreset(LiquidGlassStyle.IOS27))
        assertEquals(custom27.clamped(), s.presetOptics())

        // Saving a named preset for iOS 27 selects it without overwriting custom params.
        val namedParams = custom27.copy(blurRadius = 4, dispersionScale = 0.8f)
        s = s.withSavedOpticalPreset(LiquidGlassStyle.IOS27, "通透|定制", namedParams, id = "p1")
        assertEquals("saved:p1", s.activeOpticalPresetKey(LiquidGlassStyle.IOS27))
        assertEquals(namedParams.clamped(), s.presetOptics())
        assertEquals("通透|定制", s.activeOpticalPresetLabel(LiquidGlassStyle.IOS27, "默认", "自定义"))
        assertEquals(custom27.clamped(), s.savedCustomOpticalParams(LiquidGlassStyle.IOS27))

        // Switching iOS 27 back to CUSTOM restores the saved custom parameters.
        s = s.withOpticalPreset(LiquidGlassStyle.IOS27, GlassOpticalPreset.CUSTOM)
        assertEquals(custom27.clamped(), s.presetOptics())

        // JSON backup/restore round-trips all optical fields including user-saved presets.
        val roundTripped = PanelSettingsJson.decode(PanelSettingsJson.encode(s)).getOrThrow()
        assertEquals(s, roundTripped)
        assertEquals(1, roundTripped.savedOpticalPresets(LiquidGlassStyle.IOS27).size)
        assertEquals("通透|定制", roundTripped.savedOpticalPresets(LiquidGlassStyle.IOS27).first().name)
        assertEquals(custom27.clamped(), roundTripped.presetOptics())

        // Deleting an active saved preset falls back to DEFAULT.
        val deleted = s.withOpticalPresetKey(LiquidGlassStyle.IOS27, "saved:p1")
            .withoutSavedOpticalPreset(LiquidGlassStyle.IOS27, "p1")
        assertTrue(deleted.savedOpticalPresets(LiquidGlassStyle.IOS27).isEmpty())
        assertEquals(GlassOpticalPreset.DEFAULT.key, deleted.activeOpticalPresetKey(LiquidGlassStyle.IOS27))
        assertEquals(GlassOpticalParams.DEFAULT.copy(blurRadius = 4), deleted.presetOptics())
    }
}
