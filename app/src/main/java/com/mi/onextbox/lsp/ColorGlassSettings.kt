package com.mi.onextbox.lsp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.mi.onextbox.R
import dev.glass.soundbar.GameMultiAppVolume
import dev.glass.soundbar.PanelSettings

/** App side of the glass page. The hook side reads the same keys through [PanelSettings.read]. */
internal object ColorGlassSettings {
    const val ENABLED = PanelSettings.MASTER_KEY
    private const val TEST_CHANNEL = "soundbar_heads_up_test"
    private const val TEST_ID = 0x4347
    val packages = listOf("com.android.systemui", "com.android.launcher", GameMultiAppVolume.packageName)

    /** Every stored key, so an open page follows a change made elsewhere. */
    val keys: Set<String> = PanelSettings().toValues().keys.mapTo(mutableSetOf(ENABLED)) { PanelSettings.PREFIX + it }

    fun enabled(context: Context) = LspPreferenceStore.prefs(context).getBoolean(ENABLED, false)

    fun setEnabled(context: Context, value: Boolean) {
        ModernXposedPreferenceSync.setBooleanAndSync(context, ENABLED, value)
        if (value) requestInstalledScopes(context)
    }

    fun requestInstalledScopes(context: Context) {
        LspFrameworkService.requestScopes(packages.filterTo(mutableSetOf("system")) { pkg ->
            runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.isSuccess
        })
    }

    /** False when notifications of this app are blocked. */
    fun sendHeadsUpTest(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return false
        manager.createNotificationChannel(NotificationChannel(TEST_CHANNEL,
            context.getString(R.string.cg_heads_up_test_channel), NotificationManager.IMPORTANCE_HIGH))
        manager.notify(TEST_ID, Notification.Builder(context, TEST_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(context.getString(R.string.cg_heads_up_test_title))
            .setContentText(context.getString(R.string.cg_heads_up_test_body))
            .setContentIntent(PendingIntent.getActivity(context, TEST_ID,
                Intent(), PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true).build())
        return true
    }

    /** The light effects of the Control Center. They work without the glass and its master switch. */
    fun light(context: Context, key: String): Boolean = read(context).let { when (key) {
        PanelSettings.LIGHT_SPREAD_KEY -> it.glassLightSpread
        PanelSettings.SPARKLES_KEY -> it.sliderSparkles
        else -> it.planeFlight
    } }

    fun setLight(context: Context, key: String, value: Boolean) = read(context).let { save(context, when (key) {
        PanelSettings.LIGHT_SPREAD_KEY -> it.copy(glassLightSpread = value)
        PanelSettings.SPARKLES_KEY -> it.copy(sliderSparkles = value)
        else -> it.copy(planeFlight = value)
    }) }

    fun read(context: Context): PanelSettings = PanelSettings.fromPreferences(LspPreferenceStore.prefs(context).all)

    /** Writes only the values that differ from the stored ones. The master switch has its own setter. */
    fun save(context: Context, next: PanelSettings) {
        val changes = PanelSettings.changes(read(context), next)
        if (changes.isNotEmpty()) ModernXposedPreferenceSync.setValuesAndSync(context, changes)
    }
}
