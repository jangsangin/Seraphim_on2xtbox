package dev.glass.soundbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NativeVolumePercentageTest {
    @Test fun computesPercentageForStandardAndScaledRanges() {
        assertEquals(0, NativeVolumePercentage.computePercent(0, 16))
        assertEquals(6, NativeVolumePercentage.computePercent(1, 16))
        assertEquals(46, NativeVolumePercentage.computePercent(7, 15))
        assertEquals(62, NativeVolumePercentage.computePercent(10, 16))
        assertEquals(75, NativeVolumePercentage.computePercent(12, 16))
        assertEquals(81, NativeVolumePercentage.computePercent(13, 16))
        assertEquals(100, NativeVolumePercentage.computePercent(16, 16))
        assertEquals(100, NativeVolumePercentage.computePercent(150_000, 150_000))
    }

    @Test fun clampsOutOfRangeAndRejectsNonPositiveMax() {
        assertNull(NativeVolumePercentage.computePercent(5, 0))
        assertNull(NativeVolumePercentage.computePercent(5, -1))
        assertEquals(0, NativeVolumePercentage.computePercent(-3, 16))
        assertEquals(100, NativeVolumePercentage.computePercent(20, 16))
    }

    @Test fun scalesAndDimsSmoothlyWhenAutoThinning() {
        val d = 3f
        assertEquals(0f, NativeVolumePercentage.thinProgress(46f * d, d), 0.0001f)
        assertEquals(0f, NativeVolumePercentage.thinProgress(36f * d, d), 0.0001f)
        assertEquals(0.5f, NativeVolumePercentage.thinProgress(26f * d, d), 0.0001f)
        assertEquals(1f, NativeVolumePercentage.thinProgress(16f * d, d), 0.0001f)
        assertEquals(1f, NativeVolumePercentage.thinProgress(12f * d, d), 0.0001f)
        assertEquals(1f, NativeVolumePercentage.thinProgress(46f * d, 0f), 0.0001f)

        assertEquals(1f, NativeVolumePercentage.pillScale(46f * d, d), 0.0001f)
        assertEquals(0.9f, NativeVolumePercentage.pillScale(26f * d, d), 0.0001f)
        assertEquals(0.8f, NativeVolumePercentage.pillScale(12f * d, d), 0.0001f)
    }

    @Test fun effectiveAlphaMultipliesThinDimFactorAndClampedOpacity() {
        val d = 3f
        assertEquals(1f, NativeVolumePercentage.effectiveAlpha(46f * d, d, 1f), 0.0001f)
        assertEquals(0.75f, NativeVolumePercentage.effectiveAlpha(46f * d, d, 0.75f), 0.0001f)
        assertEquals(0.85f, NativeVolumePercentage.effectiveAlpha(26f * d, d, 1f), 0.0001f)
        assertEquals(0.7f, NativeVolumePercentage.effectiveAlpha(12f * d, d, 1f), 0.0001f)
        assertEquals(0.42f, NativeVolumePercentage.effectiveAlpha(12f * d, d, 0.6f), 0.0001f)
        assertEquals(0.7f, NativeVolumePercentage.effectiveAlpha(12f * d, d, 1.5f), 0.0001f)
        assertEquals(0f, NativeVolumePercentage.effectiveAlpha(46f * d, d, -0.5f), 0.0001f)
    }

    @Test fun clampsPillCenterInsideBoundsForThinnedBars() {
        assertEquals(69f, NativeVolumePercentage.clampedPillCenterX(69f, 90f, 6f, 132f), 0.0001f)
        assertEquals(87f, NativeVolumePercentage.clampedPillCenterX(120f, 90f, 6f, 132f), 0.0001f)
        assertEquals(51f, NativeVolumePercentage.clampedPillCenterX(18f, 90f, 6f, 132f), 0.0001f)
        assertEquals(50f, NativeVolumePercentage.clampedPillCenterX(10f, 120f, 10f, 90f), 0.0001f)
    }

    @Test fun classifiesControlCenterSlidersByHints() {
        assertEquals(
            NativeVolumePercentage.ControlCenterSliderKind.BRIGHTNESS,
            NativeVolumePercentage.classifyControlCenterSlider("com.oplus.systemui.qs.base.seek.ClipBrightnessView"),
        )
        assertEquals(
            NativeVolumePercentage.ControlCenterSliderKind.BRIGHTNESS,
            NativeVolumePercentage.classifyControlCenterSlider(
                null,
                "com.oplus.systemui.qs.slider.OplusQsDetailHookClipBrightnessView",
            ),
        )
        assertEquals(
            NativeVolumePercentage.ControlCenterSliderKind.VOLUME,
            NativeVolumePercentage.classifyControlCenterSlider("com.oplus.systemui.qs.base.seek.OplusQsVolumeIconView"),
        )
        assertEquals(
            NativeVolumePercentage.ControlCenterSliderKind.VOLUME,
            NativeVolumePercentage.classifyControlCenterSlider(
                "",
                "com.oplus.systemui.qs.slider.OplusQsDetailVolumeIconView",
            ),
        )
        assertNull(
            NativeVolumePercentage.classifyControlCenterSlider(
                "com.oplus.systemui.qs.base.seek.OplusQsVerticalSeekBar",
                "com.oplus.systemui.qs.widget.OplusQsToggleSliderLayout",
            ),
        )
    }

    @Test fun resolvesPillTextColorWithDefaultAndCustomArgb() {
        assertEquals(0xEBFFFFFF.toInt(), NativeVolumePercentage.resolvePillTextColor(null, 1f))
        assertEquals(0x76FFFFFF.toInt(), NativeVolumePercentage.resolvePillTextColor(null, 0.5f))
        assertEquals(0x6DD4D4D4, NativeVolumePercentage.resolvePillTextColor(0x6DD4D4D4, 1f))
        assertEquals(0x37D4D4D4, NativeVolumePercentage.resolvePillTextColor(0x6DD4D4D4, 0.5f))
        assertEquals(0x00D4D4D4, NativeVolumePercentage.resolvePillTextColor(0x6DD4D4D4, -1f))
        assertEquals(0x6DD4D4D4, NativeVolumePercentage.resolvePillTextColor(0x6DD4D4D4, 1.8f))
    }
}
