package dev.glass.soundbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockscreenNotificationRoutingTest {
    @Test fun shadeRowsIgnoreStaleBannerFlags() {
        with(NotificationFeatureRouting) {
            assertFalse(useHeadsUpRowFlag(true, "SHADE_LIGHT"))
            assertFalse(useHeadsUpRowFlag(true, "SHADE_DARK"))
            assertTrue(useHeadsUpRowFlag(false, "SHADE_LIGHT"))
            assertTrue(useHeadsUpRowFlag(true, null))
        }
    }
    @Test fun lockscreenShortcutsAndCapsuleSharePanelBlur() {
        assertEquals(LiquidGlassSurfaceRole.PANEL, LockscreenPanelGlass.role)
        for (radius in listOf(1, 20, 47, 80)) {
            val settings = PanelSettings().withCustomOpticalParams(
                params = GlassOpticalParams(blurRadius = radius, customBlur = true),
            )
            LiquidGlassFeature.entries.forEach { feature ->
                assertEquals(radius, settings.forFeature(feature).effectiveOpticalParams().blurRadius)
            }
        }
    }

    @Test fun rowAndStackTakePrecedenceOverBlurMode() {
        with(NotificationFeatureRouting) {
            assertTrue(onKeyguard(true, 0, 0, "SHADE_LIGHT"))
            assertTrue(onKeyguard(false, 1, 0, "SHADE_DARK"))
            assertTrue(onKeyguard(null, null, 1, "SHADE_DARK"))
            assertFalse(onKeyguard(false, 0, 1, "WALLPAPER_A"))
            assertFalse(onKeyguard(null, null, 0, "WALLPAPER_B"))
            assertTrue(onKeyguard(null, null, null, "WALLPAPER_B"))
            assertFalse(onKeyguard(null, null, null, null))
        }
    }

    @Test fun reusedRowSwitchesConfigurationsWithoutChangingSettings() {
        val settings = PanelSettings(enabled = true, lockscreenLiquidGlass = true, notificationLiquidGlass = false)
            .withFeatureConfig(LiquidGlassFeature.LOCKSCREEN, PanelSettings(shadeOverlayOpacity = 0.8f))
            .withFeatureConfig(LiquidGlassFeature.NOTIFICATION, PanelSettings(shadeOverlayOpacity = 0.2f))
        val features = listOf(false, true, false).map { locked ->
            val keyguard = NotificationFeatureRouting.onKeyguard(locked, 0, 0, "SHADE_LIGHT")
            NotificationFeatureRouting.resolveNotificationFeature(false, keyguard)
        }
        assertEquals(listOf(false, true, false), features.map { NotificationFeatureRouting.isFeatureEnabled(settings, it) })
        assertEquals(listOf(0.2f, 0.8f, 0.2f), features.map { settings.forFeature(it).shadeOverlayOpacity })
    }

    @Test fun resolvesNotificationFeatureByHeadsUpAndKeyguardState() {
        assertEquals(
            LiquidGlassFeature.HEADS_UP,
            NotificationFeatureRouting.resolveNotificationFeature(isHeadsUp = true, onKeyguard = true),
        )
        assertEquals(
            LiquidGlassFeature.HEADS_UP,
            NotificationFeatureRouting.resolveNotificationFeature(isHeadsUp = true, onKeyguard = false),
        )
        assertEquals(
            LiquidGlassFeature.LOCKSCREEN,
            NotificationFeatureRouting.resolveNotificationFeature(isHeadsUp = false, onKeyguard = true),
        )
        assertEquals(
            LiquidGlassFeature.NOTIFICATION,
            NotificationFeatureRouting.resolveNotificationFeature(isHeadsUp = false, onKeyguard = false),
        )
    }

    @Test fun featureEnabledFollowsIndependentLockscreenAndNotificationToggles() {
        val lockscreenOnly = PanelSettings(
            enabled = true,
            lockscreenLiquidGlass = true,
            notificationLiquidGlass = false,
            headsUpLiquidGlass = false,
        )
        assertTrue(NotificationFeatureRouting.isFeatureEnabled(lockscreenOnly, LiquidGlassFeature.LOCKSCREEN))
        assertFalse(NotificationFeatureRouting.isFeatureEnabled(lockscreenOnly, LiquidGlassFeature.NOTIFICATION))
        assertFalse(NotificationFeatureRouting.isFeatureEnabled(lockscreenOnly, LiquidGlassFeature.HEADS_UP))

        val notificationOnly = PanelSettings(
            enabled = true,
            lockscreenLiquidGlass = false,
            notificationLiquidGlass = true,
            headsUpLiquidGlass = true,
        )
        assertFalse(NotificationFeatureRouting.isFeatureEnabled(notificationOnly, LiquidGlassFeature.LOCKSCREEN))
        assertTrue(NotificationFeatureRouting.isFeatureEnabled(notificationOnly, LiquidGlassFeature.NOTIFICATION))
        assertTrue(NotificationFeatureRouting.isFeatureEnabled(notificationOnly, LiquidGlassFeature.HEADS_UP))
    }

    @Test fun forFeatureLockscreenUsesLockscreenOverridesIndependently() {
        val lockscreenOverride = PanelSettings(
            enabled = true,
            lockscreenLiquidGlass = true,
            notificationLiquidGlass = true,
            shadeOverlayOpacity = 0.65f,
        ).withCustomOpticalParams(
            params = GlassOpticalParams(blurRadius = 36, refractionScale = 1.4f, customBlur = true),
        )
        val notificationOverride = PanelSettings(
            enabled = true,
            lockscreenLiquidGlass = true,
            notificationLiquidGlass = true,
            shadeOverlayOpacity = 0.30f,
        ).withCustomOpticalParams(
            params = GlassOpticalParams(blurRadius = 8, refractionScale = 0.5f, customBlur = true),
        )
        val settings = PanelSettings(
            enabled = true,
            lockscreenLiquidGlass = true,
            notificationLiquidGlass = true,
        )
            .withFeatureConfig(LiquidGlassFeature.LOCKSCREEN, lockscreenOverride)
            .withFeatureConfig(LiquidGlassFeature.NOTIFICATION, notificationOverride)

        val lockscreen = settings.forFeature(LiquidGlassFeature.LOCKSCREEN)
        val notification = settings.forFeature(LiquidGlassFeature.NOTIFICATION)
        assertEquals(0.65f, lockscreen.shadeOverlayOpacity, 0.0001f)
        assertEquals(36, lockscreen.effectiveOpticalParams().blurRadius)
        assertEquals(1.4f, lockscreen.effectiveOpticalParams().refractionScale, 0.0001f)
        assertEquals(0.30f, notification.shadeOverlayOpacity, 0.0001f)
        assertEquals(8, notification.effectiveOpticalParams().blurRadius)
        assertEquals(0.5f, notification.effectiveOpticalParams().refractionScale, 0.0001f)
    }

    @Test fun classifiesControlCenterSecondaryPagesWithPriorityOverSliders() {
        assertEquals(
            ControlCenterGlassSurface.SECONDARY_PAGE,
            ControlCenterGlassRouting.classify(
                listOf("com.oplus.systemui.qs.detail.OplusQSDetailView"),
            ),
        )
        assertEquals(
            ControlCenterGlassSurface.SECONDARY_PAGE,
            ControlCenterGlassRouting.classify(
                listOf("com.oplus.systemui.viewdialog.ui.view.SysUIViewDialogFrameLayout"),
            ),
        )
        assertEquals(
            ControlCenterGlassSurface.SECONDARY_PAGE,
            ControlCenterGlassRouting.classify(
                listOf("com.oplus.systemui.qs.media.OplusQsMediaDetailPanelDialog"),
            ),
        )
        assertEquals(
            ControlCenterGlassSurface.SECONDARY_PAGE,
            ControlCenterGlassRouting.classify(
                listOf(
                    "com.oplus.systemui.qs.slider.OplusQsDetailToggleSliderLayout",
                    "com.oplus.systemui.qs.detail.binder.QSDetailContainer",
                ),
            ),
        )
    }

    @Test fun classifiesControlCenterTopButtonsSlidersDevicesAndDefaultTiles() {
        assertEquals(
            ControlCenterGlassSurface.TOP_BUTTON,
            ControlCenterGlassRouting.classify(
                listOf(
                    "com.oplus.systemui.qs.base.spotlight.SpotLightImageButton",
                    "com.oplus.systemui.plugins.qs.quickentrance.ui.view.OplusQSQuickEntranceContainerView",
                ),
            ),
        )
        assertEquals(
            ControlCenterGlassSurface.TOP_BUTTON,
            ControlCenterGlassRouting.classify(
                listOf(
                    "com.oplus.systemui.qs.base.spotlight.SpotLightImageButton",
                    "com.oplus.systemui.qs.OplusQuickStatusBarHeader",
                ),
            ),
        )
        assertEquals(
            ControlCenterGlassSurface.TOP_BUTTON,
            ControlCenterGlassRouting.classify(
                listOf("com.oplus.systemui.qs.OplusQsFooterSettingsSpotLightImageView"),
            ),
        )
        assertEquals(
            ControlCenterGlassSurface.SLIDER_OR_DEVICE,
            ControlCenterGlassRouting.classify(
                listOf("com.oplus.systemui.qs.base.seek.OplusQsVerticalSeekBar"),
            ),
        )
        assertEquals(
            ControlCenterGlassSurface.SLIDER_OR_DEVICE,
            ControlCenterGlassRouting.classify(
                listOf("com.oplus.systemui.qs.widget.OplusQsToggleSliderLayout"),
            ),
        )
        assertEquals(
            ControlCenterGlassSurface.SLIDER_OR_DEVICE,
            ControlCenterGlassRouting.classify(
                listOf("com.oplus.systemui.qs.mydevice.MyDevicePanel"),
            ),
        )
        assertEquals(
            ControlCenterGlassSurface.SLIDER_OR_DEVICE,
            ControlCenterGlassRouting.classify(
                listOf("com.oplus.systemui.qs.tiles.OplusDeviceControlsTile"),
            ),
        )
        assertEquals(
            ControlCenterGlassSurface.TILES_AND_PANELS,
            ControlCenterGlassRouting.classify(
                listOf("com.oplus.systemui.qs.tileimpl.OplusQSTileView"),
            ),
        )
        assertEquals(
            ControlCenterGlassSurface.TILES_AND_PANELS,
            ControlCenterGlassRouting.classify(
                listOf("com.oplus.systemui.qs.media.OplusQsNormalMediaPanelView"),
            ),
        )
    }

    @Test fun controlCenterMasterAndSubSwitchesGateEachSurface() {
        val masterOff = PanelSettings(
            enabled = true,
            controlCenterLiquidGlass = false,
            controlCenterTopButtonsGlass = true,
            controlCenterSlidersAndDevicesGlass = true,
            controlCenterSecondaryPagesGlass = true,
        )
        ControlCenterGlassSurface.entries.forEach { surface ->
            assertFalse(ControlCenterGlassRouting.isEnabled(masterOff, surface))
        }

        val selective = PanelSettings(
            enabled = true,
            controlCenterLiquidGlass = true,
            controlCenterTopButtonsGlass = false,
            controlCenterSlidersAndDevicesGlass = true,
            controlCenterSecondaryPagesGlass = false,
        )
        assertTrue(ControlCenterGlassRouting.isEnabled(selective, ControlCenterGlassSurface.TILES_AND_PANELS))
        assertFalse(ControlCenterGlassRouting.isEnabled(selective, ControlCenterGlassSurface.TOP_BUTTON))
        assertTrue(ControlCenterGlassRouting.isEnabled(selective, ControlCenterGlassSurface.SLIDER_OR_DEVICE))
        assertFalse(ControlCenterGlassRouting.isEnabled(selective, ControlCenterGlassSurface.SECONDARY_PAGE))

        val globalOff = selective.copy(enabled = false)
        assertFalse(ControlCenterGlassRouting.isEnabled(globalOff, ControlCenterGlassSurface.TILES_AND_PANELS))
    }
}
