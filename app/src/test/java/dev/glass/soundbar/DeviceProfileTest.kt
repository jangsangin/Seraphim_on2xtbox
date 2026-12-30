package dev.glass.soundbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceProfileTest {
    @Test fun selectScansContractsInPriorityOrder() {
        val attempts = mutableListOf<DeviceProfile>()
        val selected = DeviceProfile.select {
            attempts += it
            it == DeviceProfile.LEGACY_DYNAMIC_BLUR
        }
        assertEquals(listOf(DeviceProfile.PLATFORM_BLUR, DeviceProfile.LEGACY_DYNAMIC_BLUR), attempts)
        assertEquals(DeviceProfile.LEGACY_DYNAMIC_BLUR, selected)
        assertEquals(DeviceProfile.PLATFORM_BLUR, DeviceProfile.select { true })
        assertNull(DeviceProfile.select { false })
    }

    class LegacyView { @JvmField var mVolumeBackgroundBlurDrawable: Any? = null }
    class PlatformOwner { @JvmField var panelBackground: Any? = null }
    class PlatformView { @JvmField val blurHostHelper = PlatformOwner() }
    class LegacyHost { fun resolveVisualCapsuleInto(rect: android.graphics.Rect) = Unit }
    class PlatformHost { fun resolveVisualShapeInto(rect: android.graphics.Rect) = Unit }

    @Test fun reflectiveContractsMatchActualFieldChains() {
        DeviceProfile.verifyContract(DeviceProfile.LEGACY_DYNAMIC_BLUR, LegacyView::class.java, LegacyHost::class.java)
        DeviceProfile.verifyContract(DeviceProfile.PLATFORM_BLUR, PlatformView::class.java, PlatformHost::class.java)
    }

    @Test(expected = NoSuchMethodException::class)
    fun mismatchedSliderInterfaceIsRejected() {
        DeviceProfile.verifyContract(DeviceProfile.PLATFORM_BLUR, PlatformView::class.java, LegacyHost::class.java)
    }

    @Test(expected = NoSuchFieldException::class)
    fun missingNestedBackgroundIsRejected() {
        DeviceProfile.verifyContract(DeviceProfile.PLATFORM_BLUR, LegacyView::class.java, PlatformHost::class.java)
    }
}
