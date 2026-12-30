package dev.glass.soundbar

import com.mi.onextbox.R
import androidx.annotation.StringRes

/** Persist ARGB independently; null follows the ROM, including theme changes. */
internal enum class VolumeIconStream(val stream: Int, @param:StringRes val titleRes: Int, val key: String) {
    MEDIA(3, R.string.volume_stream_media, "media_icon_color"),
    RINGER(2, R.string.volume_stream_ringer, "ringer_icon_color"),
    NOTIFICATION(5, R.string.volume_stream_notification, "notification_icon_color"),
    ALARM(4, R.string.volume_stream_alarm, "alarm_icon_color"),
    CALL(0, R.string.volume_stream_call, "call_icon_color");

    companion object {
        fun fromStream(stream: Int): VolumeIconStream? = entries.firstOrNull {
            it.stream == stream || (it == CALL && stream == 6)
        }
    }

    fun color(settings: PanelSettings): Int? = when (this) {
        MEDIA -> settings.mediaIconColor
        RINGER -> settings.ringerIconColor
        ALARM -> settings.alarmIconColor
        NOTIFICATION -> settings.notificationIconColor
        CALL -> settings.callIconColor
    }

    fun withColor(settings: PanelSettings, color: Int?): PanelSettings = when (this) {
        MEDIA -> settings.copy(mediaIconColor = color)
        RINGER -> settings.copy(ringerIconColor = color)
        ALARM -> settings.copy(alarmIconColor = color)
        NOTIFICATION -> settings.copy(notificationIconColor = color)
        CALL -> settings.copy(callIconColor = color)
    }
}
