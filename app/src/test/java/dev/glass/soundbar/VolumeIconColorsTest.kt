package dev.glass.soundbar

import org.junit.Assert.*
import org.junit.Test

class VolumeIconColorsTest {
    @Test fun upgradeKeepsAllFiveNativeColors() {
        val settings = PanelSettings.fromValues(mapOf("enabled" to true, "tone" to 0.25f))
        VolumeIconStream.entries.forEach { assertNull(it.color(settings)) }
        assertEquals(listOf(3, 2, 5, 4, 0), VolumeIconStream.entries.map { it.stream })
    }

    @Test fun persistedArgbAndDefaultResetSurviveTheSameWriterUsedByRemoteAndSnapshot() {
        val values = mutableMapOf<String, Any?>()
        val settings = PanelSettings(mediaIconColor = 0, ringerIconColor = 0xFF123456.toInt(),
            notificationIconColor = 0x80ABCDEF.toInt(), alarmIconColor = 0x00112233, hideMultiAppVolume = true,
            callIconColor = 0x80445566.toInt())
        write(values, settings)
        assertEquals(settings, PanelSettings.fromPreferences(values))

        val reset = VolumeIconStream.NOTIFICATION.withColor(settings, null)
        write(values, reset)
        assertFalse(values.containsKey(PanelSettings.PREFIX + "notification_icon_color"))
        assertEquals(reset, PanelSettings.fromPreferences(values))
        assertEquals(0, PanelSettings.fromPreferences(values).mediaIconColor)
        assertEquals(settings.ringerIconColor, PanelSettings.fromPreferences(values).ringerIconColor)
        assertEquals(settings.alarmIconColor, PanelSettings.fromPreferences(values).alarmIconColor)
        assertEquals(settings.callIconColor, PanelSettings.fromPreferences(values).callIconColor)
        write(values, reset.copy(hideMultiAppVolume = false))
        assertFalse(PanelSettings.fromPreferences(values).hideMultiAppVolume)
    }

    @Test fun handsetAndBluetoothCallUseTheSameIndependentColor() {
        val settings = PanelSettings(alarmIconColor = 0xFF123456.toInt())
        val colored = VolumeIconStream.CALL.withColor(settings, 0x80123456.toInt())
        assertEquals(VolumeIconStream.CALL, VolumeIconStream.fromStream(0))
        assertEquals(VolumeIconStream.CALL, VolumeIconStream.fromStream(6))
        assertEquals(colored.callIconColor, VolumeIconStream.fromStream(6)?.color(colored))
        assertEquals(settings.alarmIconColor, VolumeIconStream.fromStream(4)?.color(colored))
        assertNull(VolumeIconStream.fromStream(10001))
        val values = mutableMapOf<String, Any?>()
        write(values, colored)
        assertEquals(colored, PanelSettings.fromPreferences(values))
        val reset = VolumeIconStream.CALL.withColor(colored, null)
        write(values, reset)
        assertFalse(values.containsKey(PanelSettings.PREFIX + "call_icon_color"))
        assertEquals(settings, PanelSettings.fromPreferences(values))
    }

    /** Stores the changes the way the settings page does, a null removing its key. */
    private fun write(values: MutableMap<String, Any?>, next: PanelSettings) {
        values[PanelSettings.MASTER_KEY] = true
        PanelSettings.changes(PanelSettings.fromPreferences(values), next).forEach { (key, value) ->
            if (value == null) values.remove(key) else values[key] = value
        }
    }
}
